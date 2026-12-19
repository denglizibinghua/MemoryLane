package com.memorylane.service;

import com.memorylane.entity.Memory;
import com.memorylane.repository.MemoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 记忆版本与纠错：撤销一次错误的冲突合并，恢复被错误作废的旧记忆。
 */
@Service
@RequiredArgsConstructor
public class MemoryVersionService {

    private final MemoryRepository memoryRepository;

    /**
     * 恢复一条曾因合并/冲突而失效的记忆；如果它替代了更新的记忆，新记忆同时失效。
     */
    @Transactional
    public Map<String, Object> restore(Long memoryId) {
        Memory old = memoryRepository.findById(memoryId)
                .orElseThrow(() -> new IllegalArgumentException("记忆不存在"));
        Map<String, Object> result = new LinkedHashMap<>();
        boolean wasActive = old.getValidUntil() == null;
        Long newerId = old.getSupersededBy();

        old.setValidUntil(null);
        old.setSupersededBy(null);
        old.setNeedsReview(false);
        old.setReviewReason(null);
        old = memoryRepository.save(old);

        Long expiredNewerId = null;
        if (newerId != null && !newerId.equals(old.getId())) {
            Memory newer = memoryRepository.findById(newerId).orElse(null);
            if (newer != null && newer.getValidUntil() == null) {
                newer.setValidUntil(Instant.now());
                newer.setSupersededBy(null);
                newer.setNeedsReview(true);
                newer.setReviewReason("因撤销与记忆#" + old.getId() + "的合并而失效");
                memoryRepository.save(newer);
                expiredNewerId = newer.getId();
            }
        }
        result.put("restoredId", old.getId());
        result.put("wasActive", wasActive);
        result.put("expiredNewerId", expiredNewerId);
        result.put("memory", old);
        return result;
    }

    @Transactional
    public Memory dismissReview(Long memoryId) {
        Memory memory = memoryRepository.findById(memoryId)
                .orElseThrow(() -> new IllegalArgumentException("记忆不存在"));
        memory.setNeedsReview(false);
        memory.setReviewReason(null);
        return memoryRepository.save(memory);
    }

    @Transactional(readOnly = true)
    public List<Memory> history(Long contactId) {
        return memoryRepository.findByContactIdAndValidUntilIsNotNullOrderByValidUntilDesc(contactId);
    }
}
