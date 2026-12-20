package com.memorylane.service;

import com.memorylane.config.DelegatingEmbeddingModel;
import com.memorylane.controller.AiSettingsController;
import com.memorylane.dto.UpdateMemoryRequest;
import com.memorylane.entity.Contact;
import com.memorylane.entity.Memory;
import com.memorylane.entity.MemoryCategory;
import com.memorylane.repository.ContactRepository;
import com.memorylane.repository.MemoryRepository;
import com.memorylane.retrieval.FullTextSearch;
import com.memorylane.retrieval.SemanticSearch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Reproducible PostgreSQL concurrency checks for vector write-back.
 *
 * <p>Uses a dedicated {@code memorylane_test} pgvector database (never the
 * production/eval database) and a controllable EmbeddingModel. Each test
 * truncates contacts and cascaded memories first.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.datasource.url=${MEMORYLANE_TEST_DB_URL:jdbc:postgresql://localhost:5432/memorylane_test?stringtype=unspecified}",
                "spring.datasource.username=${MEMORYLANE_TEST_DB_USER:memorylane}",
                "spring.datasource.password=${MEMORYLANE_TEST_DB_PASSWORD:memorylane123}",
                "memorylane.reminder.scheduler-enabled=false",
                "logging.level.com.memorylane=WARN",
                "logging.level.org.hibernate.SQL=WARN",
                "logging.level.org.hibernate.type.descriptor.sql=WARN"
        })
class MemoryEmbeddingConcurrencyTest {

    private static final String MODEL_KEY = "test:blocking";
    private static final float[] VEC_A = {1f, 0f, 0f, 0f};
    private static final float[] VEC_B = {0f, 1f, 0f, 0f};
    private static final float[] VEC_OTHER = {0f, 0f, 1f, 0f};

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MemoryRepository memoryRepository;
    @Autowired private ContactRepository contactRepository;
    @Autowired private MemoryMaintenanceService maintenanceService;
    @Autowired private MemoryVersionService versionService;
    @Autowired private SemanticSearch semanticSearch;
    @Autowired private DelegatingEmbeddingModel delegatingEmbeddingModel;
    @Autowired private AiSettingsController aiSettingsController;
    @Autowired private FullTextSearch fullTextSearch;

    private EmbeddingModel fakeEmbeddingModel;
    private final AtomicBoolean embeddingCalledInsideTransaction = new AtomicBoolean(false);

    @BeforeEach
    void setUp() {
        assertEquals("memorylane_test",
                jdbc.queryForObject("SELECT current_database()", String.class),
                "concurrency test must only use the isolated memorylane_test database");
        jdbc.execute("TRUNCATE TABLE contacts RESTART IDENTITY CASCADE");
        fakeEmbeddingModel = mock(EmbeddingModel.class);
        embeddingCalledInsideTransaction.set(false);
        delegatingEmbeddingModel.setDelegate(fakeEmbeddingModel, MODEL_KEY);
    }

    @AfterEach
    void tearDown() {
        delegatingEmbeddingModel.setDelegate(null, null);
    }

    @Test
    void slowEditOfVersionACannotOverwriteNewerVersionB() throws Exception {
        Seed seed = seedMemory("初始版本");
        CountDownLatch aStarted = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        when(fakeEmbeddingModel.embed(anyString())).thenAnswer(invocation -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                embeddingCalledInsideTransaction.set(true);
            }
            String text = invocation.getArgument(0);
            if (text.contains("版本A")) {
                aStarted.countDown();
                assertTrue(releaseA.await(10, TimeUnit.SECONDS), "release latch timed out");
                return VEC_A.clone();
            }
            if (text.contains("版本B")) {
                return VEC_B.clone();
            }
            return VEC_OTHER.clone();
        });

        try {
            Future<MemoryMaintenanceService.MemoryMutationResult> editA = pool.submit(
                    () -> maintenanceService.update(seed.id(),
                            new UpdateMemoryRequest("preference", "版本A", null)));
            assertTrue(aStarted.await(10, TimeUnit.SECONDS), "A embedding did not start");

            MemoryMaintenanceService.MemoryMutationResult resultB = maintenanceService.update(
                    seed.id(), new UpdateMemoryRequest("preference", "版本B", null));
            assertEquals("WRITTEN", resultB.embeddingStatus());

            releaseA.countDown();
            MemoryMaintenanceService.MemoryMutationResult resultA = editA.get(15, TimeUnit.SECONDS);

            assertEquals("版本B", jdbc.queryForObject(
                    "SELECT content FROM memories WHERE id = ?", String.class, seed.id()));
            assertEquals(0.0, distanceTo(seed.id(), VEC_B), 1e-5,
                    "row vector must belong to the latest content (B)");
            assertEquals(1.0, distanceTo(seed.id(), VEC_A), 1e-5);
            assertEquals("SKIPPED_STALE", resultA.embeddingStatus(),
                    "late A write-back must be reported as stale, not success");
            assertFalse(embeddingCalledInsideTransaction.get(),
                    "embedding model must be called outside a DB transaction");
        } finally {
            releaseA.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void slowCreateCannotOverwriteLaterEditOfTheSameRow() throws Exception {
        Contact contact = saveContact();
        CountDownLatch createStarted = new CountDownLatch(1);
        CountDownLatch releaseCreate = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        when(fakeEmbeddingModel.embed(anyString())).thenAnswer(invocation -> {
            String text = invocation.getArgument(0);
            if (text.contains("首次创建版本")) {
                createStarted.countDown();
                assertTrue(releaseCreate.await(10, TimeUnit.SECONDS));
                return VEC_A.clone();
            }
            return VEC_B.clone();
        });

        try {
            Future<MemoryMaintenanceService.MemoryMutationResult> create = pool.submit(
                    () -> maintenanceService.create(new com.memorylane.dto.CreateMemoryRequest(
                            contact.getId(), "preference", "首次创建版本", null)));
            assertTrue(createStarted.await(10, TimeUnit.SECONDS));
            Long id = jdbc.queryForObject(
                    "SELECT id FROM memories WHERE content = ?", Long.class, "首次创建版本");

            MemoryMaintenanceService.MemoryMutationResult edited = maintenanceService.update(
                    id, new UpdateMemoryRequest("preference", "随后编辑版本", null));
            assertEquals("WRITTEN", edited.embeddingStatus());

            releaseCreate.countDown();
            MemoryMaintenanceService.MemoryMutationResult created = create.get(15, TimeUnit.SECONDS);
            assertEquals("SKIPPED_STALE", created.embeddingStatus());
            assertEquals("随后编辑版本", jdbc.queryForObject(
                    "SELECT content FROM memories WHERE id = ?", String.class, id));
            assertEquals(0.0, distanceTo(id, VEC_B), 1e-5);
        } finally {
            releaseCreate.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void slowReindexInterleavedWithEditDoesNotOverwriteLatestVector() throws Exception {
        Seed seed = seedMemory("旧内容用于回填");
        CountDownLatch reindexStarted = new CountDownLatch(1);
        CountDownLatch releaseReindex = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        when(fakeEmbeddingModel.embed(anyString())).thenAnswer(invocation -> {
            String text = invocation.getArgument(0);
            if (text.contains("旧内容用于回填")) {
                reindexStarted.countDown();
                assertTrue(releaseReindex.await(10, TimeUnit.SECONDS));
                return VEC_A.clone();
            }
            if (text.contains("编辑后的新内容")) {
                return VEC_B.clone();
            }
            return VEC_OTHER.clone();
        });

        try {
            Future<ResponseEntity<Map<String, Object>>> reindex = pool.submit(
                    () -> aiSettingsController.reindexEmbeddings(null));
            assertTrue(reindexStarted.await(10, TimeUnit.SECONDS));

            MemoryMaintenanceService.MemoryMutationResult edited = maintenanceService.update(
                    seed.id(), new UpdateMemoryRequest("preference", "编辑后的新内容", null));
            assertEquals("WRITTEN", edited.embeddingStatus());

            releaseReindex.countDown();
            Map<String, Object> body = reindex.get(15, TimeUnit.SECONDS).getBody();
            assertNotNull(body);
            assertEquals(0, body.get("generated"), "stale reindex write must not count as generated");
            assertEquals(1, body.get("skipped"));
            assertEquals(0, body.get("failed"));
            assertEquals(0L, body.get("remaining"));
            assertEquals("编辑后的新内容", jdbc.queryForObject(
                    "SELECT content FROM memories WHERE id = ?", String.class, seed.id()));
            assertEquals(0.0, distanceTo(seed.id(), VEC_B), 1e-5);
        } finally {
            releaseReindex.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void softDeleteDuringGenerationDiscardsLateVectorAndCanRecover() throws Exception {
        Seed seed = seedMemory("删除前版本");
        CountDownLatch generationStarted = new CountDownLatch(1);
        CountDownLatch releaseGeneration = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        when(fakeEmbeddingModel.embed(anyString())).thenAnswer(invocation -> {
            String text = invocation.getArgument(0);
            if (text.contains("生成中版本")) {
                generationStarted.countDown();
                assertTrue(releaseGeneration.await(10, TimeUnit.SECONDS));
                return VEC_A.clone();
            }
            return VEC_B.clone();
        });

        try {
            Future<MemoryMaintenanceService.MemoryMutationResult> edit = pool.submit(
                    () -> maintenanceService.update(seed.id(),
                            new UpdateMemoryRequest("preference", "生成中版本", null)));
            assertTrue(generationStarted.await(10, TimeUnit.SECONDS));

            maintenanceService.delete(seed.id());
            releaseGeneration.countDown();
            MemoryMaintenanceService.MemoryMutationResult result = edit.get(15, TimeUnit.SECONDS);

            assertEquals("SKIPPED_STALE", result.embeddingStatus());
            assertNotNull(jdbc.queryForObject(
                    "SELECT valid_until FROM memories WHERE id = ?", Instant.class, seed.id()));
            assertFalse(jdbc.queryForObject(
                    "SELECT embedding IS NOT NULL FROM memories WHERE id = ?", Boolean.class, seed.id()),
                    "expired row must not receive a late vector");

            versionService.restore(seed.id());
            Map<String, Object> body = aiSettingsController.reindexEmbeddings(null).getBody();
            assertNotNull(body);
            assertEquals(1, body.get("generated"));
            assertEquals(0.0, distanceTo(seed.id(), VEC_A), 1e-5);
        } finally {
            releaseGeneration.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void failedLatestGenerationLeavesEmptyVectorFulltextSearchableAndReindexable() {
        Seed seed = seedMemory("原始内容");
        when(fakeEmbeddingModel.embed(anyString())).thenAnswer(invocation -> {
            String text = invocation.getArgument(0);
            if (text.contains("会失败的新内容")) {
                throw new RuntimeException("模拟嵌入故障");
            }
            return VEC_OTHER.clone();
        });

        MemoryMaintenanceService.MemoryMutationResult failed = maintenanceService.update(
                seed.id(), new UpdateMemoryRequest("preference", "会失败的新内容", null));

        assertEquals("FAILED_EMBED", failed.embeddingStatus());
        assertNotNull(failed.embeddingError());
        assertFalse(jdbc.queryForObject(
                "SELECT embedding IS NOT NULL FROM memories WHERE id = ?", Boolean.class, seed.id()));
        assertNull(jdbc.queryForObject(
                "SELECT embedding_model FROM memories WHERE id = ?", String.class, seed.id()));
        assertNull(jdbc.queryForObject(
                "SELECT embedding_dim FROM memories WHERE id = ?", Integer.class, seed.id()));
        assertEquals("会失败的新内容", jdbc.queryForObject(
                "SELECT content FROM memories WHERE id = ?", String.class, seed.id()));
        List<com.memorylane.retrieval.SearchResult> keyword =
                fullTextSearch.search("会失败的新内容", seed.contactId(), 5);
        assertTrue(keyword.stream().anyMatch(r -> r.id() == seed.id()),
                "latest content must remain findable via full-text index");

        when(fakeEmbeddingModel.embed(anyString())).thenAnswer(invocation -> VEC_B.clone());
        Map<String, Object> body = aiSettingsController.reindexEmbeddings(null).getBody();
        assertNotNull(body);
        assertEquals(1, body.get("generated"));
        assertEquals(0.0, distanceTo(seed.id(), VEC_B), 1e-5);
        SemanticSearch.QueryResult semantic =
                semanticSearch.query("会失败的新内容", seed.contactId(), 5);
        assertTrue(semantic.used());
        assertTrue(semantic.results().stream().anyMatch(r -> r.id() == seed.id()));
    }

    private Contact saveContact() {
        return contactRepository.saveAndFlush(Contact.builder()
                .name("并发测试联系人")
                .platform("wechat")
                .profile("{}")
                .build());
    }

    private Seed seedMemory(String content) {
        Contact contact = saveContact();
        Memory memory = memoryRepository.saveAndFlush(Memory.builder()
                .contact(contact)
                .category(MemoryCategory.preference)
                .content(content)
                .confidence(0.9)
                .validFrom(Instant.now())
                .needsReview(false)
                .build());
        return new Seed(memory.getId(), contact.getId());
    }

    private double distanceTo(long memoryId, float[] vector) {
        String literal = "[" + vector[0] + "," + vector[1] + "," + vector[2] + "," + vector[3] + "]";
        Double distance = jdbc.queryForObject(
                "SELECT (embedding <=> ?::vector) FROM memories WHERE id = ?",
                Double.class, literal, memoryId);
        return distance == null ? Double.NaN : distance;
    }

    private record Seed(long id, long contactId) {}
}
