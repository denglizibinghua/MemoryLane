<template>
  <div class="page">
    <PageHeader
      title="AI 设置"
      description="模型、检索与回复风格。改完保存即可生效，不用重启。"
    />

    <div v-if="loading" class="settings-loading" aria-label="正在加载设置">
      <div class="surface loading-panel">
        <el-skeleton :rows="7" animated />
      </div>
      <div class="surface loading-panel">
        <el-skeleton :rows="5" animated />
      </div>
    </div>

    <template v-else>
      <div v-if="loadError" class="load-error" role="alert">
        <el-icon :size="14"><WarningFilled /></el-icon>
        <span>{{ loadError }}</span>
        <el-button text size="small" @click="loadSettings">重试</el-button>
      </div>

      <div class="settings-layout">
        <aside class="settings-nav" aria-label="设置分区">
          <p class="nav-label">设置</p>
          <a
            v-for="s in settingsSections"
            :key="s.id"
            :href="`#${s.id}`"
            class="nav-link"
            :class="{ 'is-active': activeSection === s.id }"
            @click.prevent="scrollToSection(s.id)"
          >
            {{ s.label }}
          </a>
        </aside>

        <div class="settings-main">
          <!-- 1. 模型服务 -->
          <section id="ai-model" class="surface settings-section">
            <header class="section-head">
              <div class="section-head-copy">
                <h2 class="section-title">模型服务</h2>
                <p class="section-desc">
                  选择服务商并填入连接参数。测试连接只检查这一组 AI 配置，不会保存。
                </p>
              </div>
              <el-tag size="small" effect="plain" type="info">{{ currentProvider.name }}</el-tag>
            </header>

            <div class="provider-grid" role="radiogroup" aria-label="AI 服务商">
              <button
                v-for="p in providers"
                :key="p.key"
                type="button"
                class="provider-card"
                :class="{ 'is-selected': form.provider === p.key }"
                role="radio"
                :aria-checked="form.provider === p.key"
                @click="selectProvider(p.key)"
              >
                <span class="provider-body">
                  <span class="provider-name">{{ p.name }}</span>
                  <span v-if="p.description" class="provider-desc">{{ p.description }}</span>
                </span>
                <el-icon v-if="form.provider === p.key" class="provider-check" :size="13">
                  <Check />
                </el-icon>
              </button>
            </div>

            <el-form label-position="top" class="settings-form" @submit.prevent>
              <el-form-item :label="currentProvider.needsApiKey ? 'API Key' : 'API Key（可选）'">
                <el-input
                  v-model="form.apiKey"
                  type="password"
                  show-password
                  placeholder="输入 API Key"
                  @input="onApiKeyInput"
                />
                <p v-if="!apiKeyModified && form.apiKey" class="field-hint">
                  已保存的密钥已脱敏显示，留空则保持不变。
                </p>
              </el-form-item>

              <el-form-item label="API Base URL">
                <el-input v-model="form.apiBase" placeholder="https://api.openai.com" />
                <p v-if="currentProvider.defaultBaseUrl" class="field-hint">
                  {{ currentProvider.name }} 默认：{{ currentProvider.defaultBaseUrl }}
                </p>
              </el-form-item>

              <el-form-item label="模型">
                <el-input v-model="form.model" placeholder="gpt-4o-mini" />
                <p class="field-hint">
                  {{
                    currentProvider.defaultModel
                      ? `默认：${currentProvider.defaultModel}`
                      : '填写服务商支持的模型名'
                  }}
                </p>
              </el-form-item>

              <el-form-item label="Temperature（创造性）" class="temp-item">
                <el-slider
                  v-model="form.temperature"
                  :min="0"
                  :max="2"
                  :step="0.1"
                  show-input
                  :show-input-controls="false"
                  aria-label="Temperature"
                />
                <p class="field-hint">0 更稳，2 更发散；建议保持在 0.3 左右。</p>
              </el-form-item>
            </el-form>

            <div
              v-if="testResult"
              class="status-band"
              :class="testResult.success ? 'is-success' : 'is-danger'"
              role="status"
            >
              <el-icon :size="14">
                <component :is="testResult.success ? CircleCheck : WarningFilled" />
              </el-icon>
              <span class="status-text">{{ testResult.message }}</span>
              <button
                type="button"
                class="status-close"
                aria-label="关闭测试结果"
                @click="testResult = null"
              >
                <el-icon :size="12"><Close /></el-icon>
              </button>
            </div>

            <div class="section-actions">
              <el-button type="success" plain :loading="testing" @click="handleTest">
                测试连接
              </el-button>
              <el-button type="primary" :loading="saving" @click="handleSave">
                保存设置
              </el-button>
            </div>
          </section>

          <!-- 2. 语义搜索 -->
          <section id="semantic" class="surface settings-section">
            <header class="section-head">
              <div class="section-head-copy">
                <h2 class="section-title">语义搜索</h2>
                <p class="section-desc">
                  语义检索默认关闭；开启并配置 Embedding 服务后，记忆检索会同时使用全文与向量。
                </p>
              </div>
              <el-tag
                :type="embeddingActive ? 'success' : 'info'"
                size="small"
                effect="plain"
              >
                {{ embeddingActive ? '已激活' : '未激活' }}
              </el-tag>
            </header>

            <div class="switch-row">
              <div class="switch-copy">
                <p class="switch-title">启用语义搜索</p>
                <p class="switch-desc">关闭时只做全文检索，速度更快、结果更直接。</p>
              </div>
              <el-switch v-model="form.embeddingEnabled" aria-label="启用语义搜索" />
            </div>

            <el-form
              v-if="form.embeddingEnabled"
              label-position="top"
              class="settings-form"
              @submit.prevent
            >
              <el-form-item label="Embedding 服务商">
                <el-select
                  v-model="form.embeddingProvider"
                  placeholder="选择 Embedding 服务商"
                  aria-label="Embedding 服务商"
                  @change="onEmbeddingProviderChange"
                >
                  <el-option
                    v-for="p in embeddingProviderOptions"
                    :key="p.key"
                    :label="p.name"
                    :value="p.key"
                  />
                </el-select>
              </el-form-item>

              <el-form-item label="Embedding 模型">
                <el-input v-model="form.embeddingModel" placeholder="text-embedding-3-small" />
              </el-form-item>

              <el-form-item label="Embedding API Base URL（可选）">
                <el-input v-model="form.embeddingApiBase" :placeholder="embeddingApiPlaceholder" />
                <p class="field-hint">
                  只用于嵌入请求，不影响上面的聊天模型地址；留空使用默认地址：{{ embeddingApiPlaceholder }}
                </p>
              </el-form-item>

              <el-form-item label="Embedding API Key（可选）">
                <el-input
                  v-model="form.embeddingApiKey"
                  type="password"
                  show-password
                  :placeholder="embeddingKeyPlaceholder"
                  @input="onEmbeddingApiKeyInput"
                  @focus="onEmbeddingApiKeyFocus"
                />
                <p v-if="!embeddingApiKeyModified" class="field-hint">
                  {{
                    embeddingKeySource === 'custom'
                      ? '已保存的嵌入专用密钥已脱敏显示，留空则保持不变；直接输入新密钥可替换。'
                      : '当前沿用聊天模型 API Key；聊天与嵌入使用不同服务商时，在这里填独立的嵌入密钥。'
                  }}
                </p>
                <p v-else-if="!form.embeddingApiKey" class="field-hint">
                  保存后将清除专用密钥，改为沿用聊天模型 API Key。
                </p>
                <p v-else class="field-hint">
                  保存后嵌入请求使用这个密钥，不影响聊天模型密钥。
                </p>
                <p v-if="embeddingKeySource === 'custom' && !embeddingApiKeyModified" class="field-hint">
                  <el-button link type="primary" size="small" @click="clearEmbeddingApiKey">
                    改用聊天模型 API Key
                  </el-button>
                </p>
              </el-form-item>
            </el-form>

            <template v-if="form.embeddingEnabled">
              <div class="section-actions">
                <el-button
                  type="success"
                  plain
                  :loading="testingEmbedding"
                  @click="handleTestEmbedding"
                >
                  测试嵌入连接
                </el-button>
              </div>
              <div
                v-if="embeddingTestResult"
                class="status-band"
                :class="embeddingTestResult.success ? 'is-success' : 'is-danger'"
                role="status"
              >
                <el-icon :size="14">
                  <component :is="embeddingTestResult.success ? CircleCheck : WarningFilled" />
                </el-icon>
                <span class="status-text">
                  {{ embeddingTestResult.message }}<template v-if="embeddingTestResult.latencyMs != null">（{{ embeddingTestResult.latencyMs }}ms）</template>
                </span>
                <button
                  type="button"
                  class="status-close"
                  aria-label="关闭嵌入测试结果"
                  @click="embeddingTestResult = null"
                >
                  <el-icon :size="12"><Close /></el-icon>
                </button>
              </div>
            </template>

            <div class="embedding-status" aria-live="polite">
              <div class="embedding-status-head">
                <span class="embedding-status-title">向量状态</span>
                <el-button text size="small" :loading="statusLoading" @click="refreshEmbeddingStatus()">
                  刷新
                </el-button>
              </div>
              <dl v-if="embeddingStatus" class="embedding-facts">
                <div>
                  <dt>pgvector</dt>
                  <dd>{{ embeddingStatus.vectorExtensionVersion ? `v${embeddingStatus.vectorExtensionVersion}` : '未安装' }}</dd>
                </div>
                <div>
                  <dt>向量列</dt>
                  <dd>{{ embeddingStatus.embeddingColumnType || '缺失' }}</dd>
                </div>
                <div>
                  <dt>模型空间</dt>
                  <dd>
                    {{ embeddingStatus.modelKey || '未配置' }}{{ embeddingStatus.dimension ? ` · ${embeddingStatus.dimension} 维` : '' }}
                  </dd>
                </div>
                <div>
                  <dt>覆盖率</dt>
                  <dd>{{ embeddingStatus.validWithCurrentVector }} / {{ embeddingStatus.totalValidMemories }} 条有效记忆</dd>
                </div>
              </dl>
              <p
                v-if="embeddingStatus && (embeddingStatus.validMissingVector > 0 || embeddingStatus.validWithStaleVector > 0)"
                class="embedding-warning"
              >
                缺失向量 {{ embeddingStatus.validMissingVector }} 条<template v-if="embeddingStatus.validWithStaleVector">；其他模型/维度的旧向量 {{ embeddingStatus.validWithStaleVector }} 条（不会参与当前检索）</template>。
              </p>
              <p v-if="embeddingStatus?.lastError" class="embedding-error">{{ embeddingStatus.lastError }}</p>
              <p v-if="embeddingStatus && !embeddingStatus.active" class="embedding-hint">
                语义检索当前不可用，记忆搜索会以「仅全文检索」运行。开启并保存后即可回填向量。
              </p>
              <div v-if="embeddingStatus?.active" class="embedding-actions">
                <el-button
                  size="small"
                  :loading="reindexing"
                  :disabled="embeddingStatus.validMissingVector === 0 && embeddingStatus.validWithStaleVector === 0"
                  @click="handleReindex"
                >
                  回填缺失向量
                </el-button>
                <span v-if="reindexSummary" class="reindex-result">{{ reindexSummary }}</span>
              </div>
            </div>
          </section>

          <!-- 3. 回复风格 -->
          <section id="advisor-retrieval" class="surface settings-section">
            <header class="section-head">
              <div class="section-head-copy">
                <h2 class="section-title">军师检索</h2>
                <p class="section-desc">
                  军师会按需求路由：闲聊少取记忆、查事实可重排、生成回复用混合检索。
                </p>
              </div>
              <el-tag size="small" effect="plain" :type="form.factRerankEnabled ? 'success' : 'info'">
                {{ form.factRerankEnabled ? '按需重排已开' : '按需重排关闭' }}
              </el-tag>
            </header>

            <div class="switch-row">
              <div class="switch-copy">
                <p class="switch-title">查事实时按需重排</p>
                <p class="switch-desc">
                  仅在需求识别为「查事实」时调用当前聊天模型筛选候选记忆；耗时约多 0.8–1.5 秒并产生少量模型用量，失败或超时会自动回退混合顺序。
                </p>
              </div>
              <el-switch v-model="form.factRerankEnabled" aria-label="查事实时按需重排" />
            </div>
            <p class="section-note">
              <el-icon :size="12"><InfoFilled /></el-icon>
              <span>上下文上限固定为最近 8 条消息、总计 2000 字、每条 300 字，避免长对话把提示词撑大。</span>
            </p>
          </section>

          <!-- 4. 回复风格 -->
          <section id="reply-style" class="surface settings-section">
            <header class="section-head">
              <div class="section-head-copy">
                <h2 class="section-title">回复风格</h2>
                <p class="section-desc">决定军师写建议时的语感。它只影响措辞，不改动你的记忆数据。</p>
              </div>
            </header>

            <div class="style-grid" role="radiogroup" aria-label="AI 回复风格">
              <button
                v-for="s in styleOptions"
                :key="s.value"
                type="button"
                class="style-card"
                :class="{ 'is-selected': form.advisorStyle === s.value }"
                role="radio"
                :aria-checked="form.advisorStyle === s.value"
                @click="form.advisorStyle = s.value"
              >
                <span class="style-radio" aria-hidden="true"></span>
                <span class="style-copy">
                  <span class="style-label">{{ s.label }}</span>
                  <span class="style-desc">{{ s.desc }}</span>
                </span>
              </button>
            </div>

            <p class="section-note">
              <el-icon :size="12"><InfoFilled /></el-icon>
              <span>当前：{{ currentStyleDesc }}。保存后，军师的建议会按这个风格来写。</span>
            </p>
          </section>

          <!-- 4. Prompt 模板 -->
          <section id="prompts" class="surface settings-section">
            <header class="section-head">
              <div class="section-head-copy">
                <h2 class="section-title">Prompt 模板</h2>
                <p class="section-desc">调整军师读取记忆、组织回复时使用的系统提示词。</p>
              </div>
              <el-tag
                :type="editedCount > 0 ? 'warning' : 'info'"
                size="small"
                effect="plain"
              >
                {{ editedCount > 0 ? `已编辑 ${editedCount} 个` : '默认' }}
              </el-tag>
            </header>

            <div v-if="templateError" class="inline-error" role="alert">
              <el-icon :size="14"><WarningFilled /></el-icon>
              <span>{{ templateError }}</span>
              <el-button text size="small" @click="loadTemplates">重试</el-button>
            </div>

            <div v-if="templateLoading" class="prompt-loading">
              <el-skeleton :rows="4" animated />
            </div>

            <p v-else-if="!templates.length" class="quiet-note">没有可编辑的模板。</p>

            <template v-else>
              <el-collapse v-model="activeTemplates" class="template-list">
                <el-collapse-item
                  v-for="tmpl in templates"
                  :key="tmpl.key"
                  :name="tmpl.key"
                >
                  <template #title>
                    <span class="template-name">{{ tmpl.name }}</span>
                    <el-tag
                      v-if="isTemplateEdited(tmpl.key)"
                      size="small"
                      type="warning"
                      effect="plain"
                      class="template-tag"
                    >
                      已修改
                    </el-tag>
                  </template>

                  <p v-if="tmpl.description" class="template-desc">{{ tmpl.description }}</p>

                  <el-input
                    v-model="templateEdits[tmpl.key]"
                    type="textarea"
                    :rows="10"
                    class="template-textarea"
                    spellcheck="false"
                  />

                  <div class="template-foot">
                    <span class="template-meta tabular">
                      {{ (templateEdits[tmpl.key] || '').length }} 字符
                    </span>
                    <el-button
                      size="small"
                      text
                      type="danger"
                      :disabled="!isTemplateEdited(tmpl.key)"
                      @click="resetTemplate(tmpl.key)"
                    >
                      恢复默认
                    </el-button>
                  </div>
                </el-collapse-item>
              </el-collapse>

              <div class="template-actions">
                <el-button type="primary" :loading="savingTemplates" @click="handleSaveTemplates">
                  保存模板
                </el-button>
              </div>
            </template>
          </section>

          <!-- 5. 截图 OCR -->
          <section id="ocr" class="surface settings-section">
            <header class="section-head">
              <div class="section-head-copy">
                <h2 class="section-title">截图 OCR</h2>
                <p class="section-desc">
                  截图导入优先使用 AI 视觉模型识别文字。如果 AI 失败（超时 / 无视觉能力 / 未配置），
                  自动切换到 Tesseract 离线 OCR 作为备用。
                </p>
              </div>
              <el-tag
                :type="ocrStatus.tesseractAvailable ? 'success' : 'danger'"
                size="small"
                effect="plain"
              >
                {{ ocrStatus.tesseractAvailable ? '离线可用' : '离线不可用' }}
              </el-tag>
            </header>

            <div class="ocr-row">
              <el-tag
                :type="ocrStatus.fallbackEnabled ? 'success' : 'info'"
                size="small"
                effect="plain"
              >
                自动回退：{{ ocrStatus.fallbackEnabled ? '已启用' : '已禁用' }}
              </el-tag>
              <span v-if="!ocrStatus.tesseractAvailable" class="ocr-hint">
                {{ ocrStatus.unavailableReason || '需在 server/tessdata/tessdata/ 下放置 chi_sim.traineddata 和 eng.traineddata' }}
              </span>
            </div>
          </section>

          <div class="save-dock">
            <span class="save-note">保存会同时写入模型、语义搜索与回复风格。</span>
            <el-button type="primary" :loading="saving" @click="handleSave">保存设置</el-button>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { Check, CircleCheck, Close, InfoFilled, WarningFilled } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import {
  getAiSettings,
  updateAiSettings,
  testAiConnection,
  getPromptTemplates,
  updatePromptTemplates,
  getOcrStatus,
  getEmbeddingStatus,
  reindexEmbeddings,
  testEmbeddingConnection,
  type AiSettings,
  type EmbeddingTestResult,
  type ProviderInfo,
  type PromptTemplateMeta,
  type OcrStatus,
  type EmbeddingStatus,
  type ReindexResult,
} from '@/api/settings'
import PageHeader from '@/components/PageHeader.vue'

interface ProviderDefault {
  name: string
  defaultModel: string
  defaultBaseUrl: string
  needsApiKey: boolean
}

const providerDefaults: Record<string, ProviderDefault> = {
  openai:     { name: 'OpenAI',         defaultModel: 'gpt-4o-mini',                 defaultBaseUrl: 'https://api.openai.com',     needsApiKey: true },
  deepseek:   { name: 'DeepSeek',       defaultModel: 'deepseek-chat',                 defaultBaseUrl: 'https://api.deepseek.com',    needsApiKey: true },
  ollama:     { name: 'Ollama (本地)',   defaultModel: 'qwen2.5:7b',                  defaultBaseUrl: 'http://localhost:11434',     needsApiKey: false },
  anthropic:  { name: 'Anthropic',       defaultModel: 'claude-3-5-sonnet-latest',    defaultBaseUrl: 'https://api.anthropic.com', needsApiKey: true },
  dashscope:  { name: '通义千问',       defaultModel: 'qwen-plus',                    defaultBaseUrl: '',                           needsApiKey: true },
  zhipuai:    { name: '智谱 GLM',       defaultModel: 'glm-4-flash',                  defaultBaseUrl: '',                           needsApiKey: true },
  moonshot:   { name: 'Kimi (月之暗面)', defaultModel: 'moonshot-v1-8k',              defaultBaseUrl: 'https://api.moonshot.cn',   needsApiKey: true },
  custom:     { name: '自定义 (OpenAI 兼容)', defaultModel: 'gpt-4o-mini',           defaultBaseUrl: '',                           needsApiKey: true },
}

const providerDescriptions: Record<string, string> = {
  openai: '通用能力强，图片与长文本都稳。',
  deepseek: '中文理解好，价格低，响应快。',
  ollama: '本机运行，不联网，需要先装模型。',
  anthropic: '长文与细腻语气见长。',
  dashscope: '阿里云通义千问，国内直连。',
  zhipuai: '智谱 GLM，中文场景友好。',
  moonshot: 'Kimi，长文本处理见长。',
  custom: '任何 OpenAI 兼容接口。',
}

const settingsSections = [
  { id: 'ai-model', label: '模型服务' },
  { id: 'semantic', label: '语义搜索' },
  { id: 'advisor-retrieval', label: '军师检索' },
  { id: 'reply-style', label: '回复风格' },
  { id: 'prompts', label: 'Prompt 模板' },
  { id: 'ocr', label: '截图 OCR' },
]

const activeSection = ref('ai-model')

const loading = ref(false)
const loadError = ref('')
const saving = ref(false)
const testing = ref(false)
const testingEmbedding = ref(false)
const apiKeyModified = ref(false)
const embeddingApiKeyModified = ref(false)
const embeddingKeySource = ref<'custom' | 'chat' | 'none'>('none')
const embeddingTestResult = ref<EmbeddingTestResult | null>(null)
const testResult = ref<{ success: boolean; message: string } | null>(null)

const form = ref<AiSettings>({
  provider: 'openai',
  apiKey: '',
  apiBase: '',
  model: '',
  temperature: 0.3,
  embeddingEnabled: false,
  embeddingProvider: 'openai',
  embeddingModel: '',
  embeddingApiBase: '',
  embeddingApiKey: '',
  advisorStyle: 'default',
  factRerankEnabled: false,
})

const serverProviders = ref<ProviderInfo[]>([])
const embeddingActive = ref(false)
const embeddingProviders = ref<ProviderInfo[]>([])
const embeddingStatus = ref<EmbeddingStatus | null>(null)
const statusLoading = ref(false)
const reindexing = ref(false)
const reindexResult = ref<ReindexResult | null>(null)

const embeddingApiPlaceholder = computed(() =>
  form.value.embeddingProvider === 'ollama'
    ? 'http://localhost:11434'
    : form.value.embeddingProvider === 'zhipuai'
      ? 'https://open.bigmodel.cn/api/paas'
      : 'https://api.openai.com'
)

const embeddingKeyPlaceholder = computed(() =>
  form.value.embeddingProvider === 'ollama'
    ? '本地 Ollama 无需密钥'
    : '留空沿用聊天模型 API Key'
)

const reindexSummary = computed(() => {
  const r = reindexResult.value
  if (!r) return ''
  const base = `生成 ${r.generated} · 跳过 ${r.skipped} · 失败 ${r.failed} · 剩余 ${r.remaining}`
  return r.aborted ? `${base}（已中止：${r.abortReason || '连续失败'}）` : base
})

const providers = computed(() => {
  if (serverProviders.value.length > 0) {
    return serverProviders.value.map((p) => ({
      key: p.key,
      name: p.name,
      description: p.description || providerDescriptions[p.key] || '',
    }))
  }
  return Object.entries(providerDefaults).map(([key, v]) => ({
    key,
    name: v.name,
    description: providerDescriptions[key] || '',
  }))
})

const currentProvider = computed(() => {
  const key = form.value.provider
  const server = serverProviders.value.find((p) => p.key === key)
  if (server) {
    return {
      name: server.name,
      defaultModel: server.defaultModel,
      defaultBaseUrl: server.defaultBaseUrl,
      needsApiKey: server.needsApiKey,
    }
  }
  const local = providerDefaults[key]
  return local || providerDefaults.openai
})

const embeddingProviderOptions = computed(() => {
  if (embeddingProviders.value.length > 0) {
    return embeddingProviders.value.map((p) => ({
      key: p.key,
      name: p.name,
    }))
  }
  return Object.entries(embeddingModelDefaults).map(([key]) => ({
    key,
    name: providerDefaults[key]?.name || key,
  }))
})

function isMaskedApiKey(key: string): boolean {
  if (!key) return false
  return key.includes('***') || (key.includes('...') && key.length < 20)
}

function onApiKeyInput() {
  apiKeyModified.value = true
}

function onEmbeddingApiKeyInput() {
  embeddingApiKeyModified.value = true
  embeddingTestResult.value = null
}

function onEmbeddingApiKeyFocus(event: FocusEvent) {
  if (embeddingApiKeyModified.value) return
  const input = event.target as HTMLInputElement | null
  if (input && embeddingKeySource.value === 'custom' && isMaskedApiKey(form.value.embeddingApiKey || '')) {
    input.select()
  }
}

function clearEmbeddingApiKey() {
  form.value.embeddingApiKey = ''
  embeddingApiKeyModified.value = true
  embeddingTestResult.value = null
}

function selectProvider(key: string) {
  form.value.provider = key
  onProviderChange(key)
}

function onProviderChange(newProvider: string) {
  const def = providerDefaults[newProvider] || currentProvider.value
  const modelDefault = (def as ProviderDefault).defaultModel || ''
  const baseDefault = (def as ProviderDefault).defaultBaseUrl || ''

  // Only auto-fill if current values are empty or look like defaults
  if (!form.value.model || Object.values(providerDefaults).some((d) => d.defaultModel === form.value.model)) {
    form.value.model = modelDefault
  }
  if (!form.value.apiBase || Object.values(providerDefaults).some((d) => d.defaultBaseUrl === form.value.apiBase)) {
    form.value.apiBase = baseDefault
  }
}

const embeddingModelDefaults: Record<string, string> = {
  openai: 'text-embedding-3-small',
  zhipuai: 'embedding-2',
  ollama: 'nomic-embed-text',
}

function onEmbeddingProviderChange(newProvider: string) {
  const defaultModel = embeddingModelDefaults[newProvider] || ''
  if (defaultModel) {
    form.value.embeddingModel = defaultModel
  }
}

const styleOptions = [
  { value: 'default', label: '默认', desc: '自然得体，不添加额外风格' },
  { value: 'humorous', label: '幽默', desc: '风趣俏皮，用梗和调侃让对话轻松有趣' },
  { value: 'cute', label: '可爱', desc: '软萌治愈，带撒娇语气和温暖的回应' },
  { value: 'gentle', label: '温柔', desc: '细腻体贴，让对方感到被理解和关心' },
  { value: 'cool', label: '高冷', desc: '话少但到位，简洁有力不啰嗦' },
  { value: 'tsundere', label: '傲娇', desc: '嘴上嫌弃行动关心，傲娇属性拉满' },
]

const currentStyleDesc = computed(() => {
  const found = styleOptions.find(s => s.value === form.value.advisorStyle)
  return found ? found.desc : ''
})

function scrollToSection(id: string) {
  activeSection.value = id
  const el = document.getElementById(id)
  if (!el) return
  const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  el.scrollIntoView({ behavior: reduceMotion ? 'auto' : 'smooth', block: 'start' })
}

async function loadSettings() {
  loading.value = true
  loadError.value = ''
  try {
    const data = await getAiSettings()
    if (data.providers && data.providers.length > 0) {
      serverProviders.value = data.providers
    }
    form.value.provider = data.provider || 'openai'
    form.value.apiBase = data.apiBase || ''
    form.value.model = data.model || ''
    form.value.temperature = data.temperature ?? 0.3
    form.value.embeddingEnabled = data.embeddingEnabled ?? false
    form.value.embeddingProvider = data.embeddingProvider || 'openai'
    form.value.embeddingModel = data.embeddingModel || ''
    form.value.embeddingApiBase = data.embeddingApiBase || ''
    form.value.embeddingApiKey = data.embeddingApiKey || ''
    embeddingApiKeyModified.value = false
    embeddingKeySource.value = (data.embeddingKeySource as 'custom' | 'chat' | 'none') || (data.embeddingApiKey ? 'custom' : 'none')
    embeddingTestResult.value = null
    form.value.advisorStyle = data.advisorStyle || 'default'
    form.value.factRerankEnabled = data.factRerankEnabled ?? false
    embeddingActive.value = data.embeddingActive ?? false
    if (data.embeddingProviders && data.embeddingProviders.length > 0) {
      embeddingProviders.value = data.embeddingProviders
    }

    if (data.apiKey && isMaskedApiKey(data.apiKey)) {
      form.value.apiKey = data.apiKey
      apiKeyModified.value = false
    } else if (data.apiKey) {
      form.value.apiKey = data.apiKey
      apiKeyModified.value = false
    } else {
      form.value.apiKey = ''
      apiKeyModified.value = false
    }
    refreshEmbeddingStatus(true)
  } catch (e: any) {
    const message = e?.response?.data?.message || e?.message || '未知错误'
    loadError.value = '加载设置失败：' + message
    ElMessage.error('加载设置失败：' + message)
  } finally {
    loading.value = false
  }
}

async function handleTest() {
  testing.value = true
  testResult.value = null
  try {
    const payload = buildPayload()
    const result = await testAiConnection(payload)
    testResult.value = result
  } catch (e: any) {
    testResult.value = {
      success: false,
      message: e?.response?.data?.message || e?.message || '连接测试失败',
    }
  } finally {
    testing.value = false
  }
}

async function handleTestEmbedding() {
  testingEmbedding.value = true
  embeddingTestResult.value = null
  try {
    embeddingTestResult.value = await testEmbeddingConnection(buildPayload())
  } catch (e: any) {
    embeddingTestResult.value = {
      success: false,
      message: e?.response?.data?.message || e?.message || '嵌入连接测试失败',
    }
  } finally {
    testingEmbedding.value = false
  }
}

async function handleSave() {
  saving.value = true
  try {
    const payload = buildPayload()
    const data = await updateAiSettings(payload)
    ElMessage.success('设置已保存')
    // After save, if apiKey was sent, server might return masked version
    if (data.apiKey && isMaskedApiKey(data.apiKey)) {
      form.value.apiKey = data.apiKey
      apiKeyModified.value = false
    }
    form.value.embeddingApiKey = data.embeddingApiKey || ''
    embeddingApiKeyModified.value = false
    embeddingKeySource.value = (data.embeddingKeySource as 'custom' | 'chat' | 'none') || (data.embeddingApiKey ? 'custom' : 'none')
    embeddingTestResult.value = null
    embeddingActive.value = data.embeddingActive ?? embeddingActive.value
    form.value.embeddingApiBase = data.embeddingApiBase || ''
    loadError.value = ''
    refreshEmbeddingStatus(true)
  } catch (e: any) {
    ElMessage.error('保存失败：' + (e?.response?.data?.message || e?.message || '未知错误'))
  } finally {
    saving.value = false
  }
}

function buildPayload(): AiSettings {
  return {
    provider: form.value.provider,
    apiKey: apiKeyModified.value ? form.value.apiKey : '',
    apiBase: form.value.apiBase,
    model: form.value.model,
    temperature: form.value.temperature,
    embeddingEnabled: form.value.embeddingEnabled,
    embeddingProvider: form.value.embeddingProvider,
    embeddingModel: form.value.embeddingModel,
    embeddingApiBase: form.value.embeddingApiBase || '',
    embeddingApiKey: embeddingApiKeyModified.value ? (form.value.embeddingApiKey || '').trim() : undefined,
    advisorStyle: form.value.advisorStyle,
    factRerankEnabled: form.value.factRerankEnabled,
  }
}

// --- Embedding status / backfill ---

async function refreshEmbeddingStatus(silent = false) {
  statusLoading.value = true
  try {
    embeddingStatus.value = await getEmbeddingStatus()
  } catch (e: any) {
    if (!silent) {
      ElMessage.error('获取向量状态失败：' + (e?.response?.data?.message || e?.message || '未知错误'))
    }
  } finally {
    statusLoading.value = false
  }
}

async function handleReindex() {
  reindexing.value = true
  reindexResult.value = null
  try {
    const r = await reindexEmbeddings()
    reindexResult.value = r
    if (r.aborted) {
      ElMessage.warning(`回填已中止：${r.abortReason || '连续失败'}`)
    } else if (r.failed > 0) {
      ElMessage.warning(`回填完成，但有 ${r.failed} 条失败`)
    } else {
      ElMessage.success(`回填完成：生成 ${r.generated} 条`)
    }
    await refreshEmbeddingStatus(true)
  } catch (e: any) {
    ElMessage.error('回填失败：' + (e?.response?.data?.message || e?.message || '未知错误'))
  } finally {
    reindexing.value = false
  }
}

// --- Prompt Templates ---

const templates = ref<PromptTemplateMeta[]>([])
const templateEdits = ref<Record<string, string>>({})
const templateOriginals = ref<Record<string, string>>({})
const activeTemplates = ref<string[]>([])
const templateLoading = ref(false)
const templateError = ref('')
const savingTemplates = ref(false)

const editedCount = computed(() => {
  return templates.value.filter((t) => isTemplateEdited(t.key)).length
})

function isTemplateEdited(key: string): boolean {
  const original = templateOriginals.value[key]
  const current = templateEdits.value[key]
  return original !== undefined && current !== undefined && original !== current
}

async function loadTemplates() {
  templateLoading.value = true
  templateError.value = ''
  try {
    const data = await getPromptTemplates()
    const list = Object.values(data) as PromptTemplateMeta[]
    templates.value = list
    const edits: Record<string, string> = {}
    const originals: Record<string, string> = {}
    for (const t of list) {
      edits[t.key] = t.content
      originals[t.key] = t.content
    }
    templateEdits.value = edits
    templateOriginals.value = originals
  } catch (e: any) {
    const message = e?.response?.data?.message || e?.message || '未知错误'
    templateError.value = '加载 Prompt 模板失败：' + message
    ElMessage.error('加载 Prompt 模板失败：' + message)
  } finally {
    templateLoading.value = false
  }
}

function resetTemplate(key: string) {
  templateEdits.value[key] = templateOriginals.value[key]
}

async function handleSaveTemplates() {
  savingTemplates.value = true
  try {
    // Build diff: only send changed templates
    const updates: Record<string, string> = {}
    for (const t of templates.value) {
      if (isTemplateEdited(t.key)) {
        updates[t.key] = templateEdits.value[t.key]
      }
    }
    if (Object.keys(updates).length === 0) {
      ElMessage.info('没有修改，无需保存')
      return
    }
    await updatePromptTemplates(updates)
    // Update originals to reflect saved state
    for (const key of Object.keys(updates)) {
      templateOriginals.value[key] = templateEdits.value[key]
    }
    ElMessage.success('Prompt 模板已保存')
  } catch (e: any) {
    ElMessage.error('保存模板失败：' + (e?.response?.data?.message || e?.message || '未知错误'))
  } finally {
    savingTemplates.value = false
  }
}

onMounted(() => {
  loadSettings()
  loadTemplates()
  loadOcrStatus()
  refreshEmbeddingStatus(true)
})

// --- OCR Status ---

const ocrStatus = ref<OcrStatus>({ tesseractAvailable: false, fallbackEnabled: true })

async function loadOcrStatus() {
  try {
    const data = await getOcrStatus()
    ocrStatus.value = data
  } catch {
    // OCR status is informational — fail silently
  }
}
</script>

<style scoped>
.settings-layout {
  display: grid;
  grid-template-columns: 200px minmax(0, 1fr);
  gap: 40px;
  align-items: start;
}

/* ── Section nav ───────────────────────────────────────────── */

.settings-nav {
  position: sticky;
  top: 28px;
  display: flex;
  flex-direction: column;
  padding-top: 2px;
}

.nav-label {
  padding: 0 10px 9px;
  margin-bottom: 6px;
  border-bottom: 1px solid var(--line-strong);
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.12em;
  color: var(--faint);
}

.nav-link {
  position: relative;
  padding: 7px 10px 7px 22px;
  border-radius: var(--r-sm);
  font-size: 12.5px;
  line-height: 1.4;
  color: var(--muted);
  transition: color 0.15s ease, background-color 0.15s ease;
}

.nav-link::before {
  content: '';
  position: absolute;
  left: 9px;
  top: 50%;
  width: 4px;
  height: 4px;
  margin-top: -2px;
  border-radius: 50%;
  background: transparent;
  transition: background-color 0.15s ease;
}

.nav-link:hover {
  background: var(--wash);
  color: var(--ink);
}

.nav-link.is-active {
  background: var(--accent-tint);
  color: var(--accent);
  font-weight: 600;
}

.nav-link.is-active::before {
  background: var(--accent);
}

/* ── Column ────────────────────────────────────────────────── */

.settings-main {
  display: flex;
  flex-direction: column;
  gap: 22px;
  max-width: 760px;
  min-width: 0;
}

.settings-section {
  padding: 24px 26px;
  scroll-margin-top: 24px;
}

.section-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 18px;
}

.section-head-copy {
  min-width: 0;
}

.section-title {
  font-size: 16px;
  font-weight: 620;
  letter-spacing: -0.015em;
  color: var(--ink);
}

.section-desc {
  max-width: 56ch;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.65;
  color: var(--muted);
}

/* ── Providers ─────────────────────────────────────────────── */

.provider-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin-bottom: 20px;
}

.provider-card {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: 8px;
  min-width: 0;
  padding: 12px 13px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--paper);
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.provider-card:hover {
  border-color: var(--line-strong);
  background: #faf9f4;
}

.provider-card.is-selected {
  border-color: var(--accent);
  background: var(--accent-tint);
}

.provider-body {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-width: 0;
}

.provider-name {
  font-size: 13.5px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--ink);
  overflow-wrap: anywhere;
}

.provider-card.is-selected .provider-name {
  color: var(--accent-strong);
}

.provider-desc {
  margin-top: 2px;
  font-size: 11px;
  line-height: 1.5;
  color: var(--faint);
  overflow-wrap: anywhere;
}

.provider-check {
  margin-top: 1px;
  color: var(--accent);
  flex-shrink: 0;
}

/* ── Form ──────────────────────────────────────────────────── */

.settings-form :deep(.el-form-item) {
  margin-bottom: 16px;
}

.settings-form :deep(.el-form-item:last-child) {
  margin-bottom: 0;
}

.settings-form :deep(.el-form-item__label) {
  font-size: 12.5px;
  font-weight: 550;
  color: var(--ink-2);
}

.settings-form :deep(.el-form-item__content) {
  flex-direction: column;
  align-items: stretch;
}

.field-hint {
  width: 100%;
  margin-top: 5px;
  font-size: 11px;
  line-height: 1.55;
  color: var(--faint);
  overflow-wrap: anywhere;
}

.temp-item :deep(.el-input__inner) {
  font-variant-numeric: tabular-nums;
}

.switch-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding-bottom: 18px;
}

.switch-copy {
  min-width: 0;
}

.switch-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink);
}

.switch-desc {
  margin-top: 2px;
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--faint);
}

/* ── Status bands ──────────────────────────────────────────── */

.status-band {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-top: 18px;
  padding: 10px 12px;
  border-radius: var(--r-sm);
  font-size: 12px;
  line-height: 1.6;
}

.status-band :deep(.el-icon) {
  margin-top: 2px;
  flex-shrink: 0;
}

.status-band.is-success {
  background: var(--success-tint);
  color: #245a43;
}

.status-band.is-danger {
  background: var(--danger-tint);
  color: #8f2f25;
}

.status-text {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}

.status-close {
  display: grid;
  place-items: center;
  width: 20px;
  height: 20px;
  margin: -2px -4px 0 0;
  border: 0;
  border-radius: var(--r-xs);
  background: transparent;
  color: inherit;
  opacity: 0.65;
  cursor: pointer;
}

.status-close:hover {
  opacity: 1;
  background: rgba(27, 26, 22, 0.06);
}

.section-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 18px;
  padding-top: 18px;
  border-top: 1px solid var(--line);
}

.section-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

/* ── Reply styles ──────────────────────────────────────────── */

.style-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.style-card {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
  padding: 11px 12px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--paper);
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.style-card:hover {
  border-color: var(--line-strong);
  background: #faf9f4;
}

.style-card.is-selected {
  border-color: var(--accent);
  background: var(--accent-tint);
}

.style-radio {
  display: grid;
  place-items: center;
  width: 14px;
  height: 14px;
  margin-top: 2px;
  border: 1px solid var(--line-strong);
  border-radius: 50%;
  background: var(--paper);
  flex-shrink: 0;
}

.style-card.is-selected .style-radio {
  border-color: var(--accent);
}

.style-card.is-selected .style-radio::after {
  content: '';
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--accent);
}

.style-copy {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.style-label {
  font-size: 13px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--ink);
}

.style-desc {
  margin-top: 2px;
  font-size: 11px;
  line-height: 1.55;
  color: var(--faint);
}

.section-note {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--line);
  font-size: 11px;
  line-height: 1.6;
  color: var(--faint);
}

.section-note :deep(.el-icon) {
  margin-top: 2px;
  flex-shrink: 0;
}

/* ── Prompt templates ──────────────────────────────────────── */

.prompt-loading {
  padding: 4px 0;
}

.quiet-note {
  padding: 14px 0;
  font-size: 11.5px;
  color: var(--faint);
}

.inline-error {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 14px;
  padding: 9px 11px;
  border-radius: var(--r-sm);
  background: var(--danger-tint);
  color: #8f2f25;
  font-size: 11.5px;
  line-height: 1.6;
}

.inline-error span {
  flex: 1;
  min-width: 0;
}

.template-list {
  margin-top: -4px;
}

.template-list :deep(.el-collapse-item__header) {
  min-height: 46px;
  padding: 6px 0;
  gap: 8px;
  font-size: 13.5px;
  color: var(--ink);
}

.template-list :deep(.el-collapse-item__arrow) {
  margin-left: 8px;
  color: var(--faint);
}

.template-list :deep(.el-collapse-item__content) {
  padding-bottom: 16px;
}

.template-name {
  flex: 1;
  min-width: 0;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink);
  overflow-wrap: anywhere;
}

.template-tag {
  flex-shrink: 0;
}

.template-desc {
  margin: 0 0 10px;
  font-size: 12px;
  line-height: 1.65;
  color: var(--muted);
}

.template-textarea :deep(.el-textarea__inner) {
  min-height: 220px;
  padding: 12px 14px;
  background: #faf9f4;
  font-family: var(--font-mono);
  font-size: 12px;
  line-height: 1.7;
}

.template-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 8px;
}

.template-meta {
  font-size: 10.5px;
  color: var(--faint);
}

.template-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}

/* ── OCR ───────────────────────────────────────────────────── */

.ocr-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.ocr-hint {
  min-width: 0;
  font-size: 11px;
  line-height: 1.6;
  color: var(--faint);
  overflow-wrap: anywhere;
}

/* ── Save dock ─────────────────────────────────────────────── */

.save-dock {
  position: static;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 14px;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--r-md);
}

.save-note {
  min-width: 0;
  font-size: 11px;
  line-height: 1.5;
  color: var(--faint);
}

/* ── States ────────────────────────────────────────────────── */

.load-error {
  display: flex;
  align-items: center;
  gap: 8px;
  max-width: 760px;
  margin-bottom: 18px;
  padding: 10px 12px;
  border-radius: var(--r-sm);
  background: var(--danger-tint);
  color: #8f2f25;
  font-size: 12px;
  line-height: 1.6;
}

.load-error span {
  flex: 1;
  min-width: 0;
}

.settings-loading {
  display: flex;
  flex-direction: column;
  gap: 22px;
  max-width: 760px;
}

.loading-panel {
  padding: 24px 26px;
}

/* ── Responsive ────────────────────────────────────────────── */

@media (max-width: 1100px) {
  .settings-layout {
    grid-template-columns: 180px minmax(0, 1fr);
    gap: 28px;
  }
}

@media (max-width: 960px) {
  .settings-layout {
    grid-template-columns: 1fr;
    gap: 18px;
  }

  .settings-nav {
    position: static;
    flex-direction: row;
    gap: 6px;
    min-width: 0;
    max-width: 100%;
    overflow-x: auto;
    padding: 0 0 2px;
    scrollbar-width: none;
  }

  .settings-nav::-webkit-scrollbar {
    display: none;
  }

  .nav-label {
    display: none;
  }

  .nav-link {
    flex-shrink: 0;
    display: inline-flex;
    align-items: center;
    height: 40px;
    padding: 0 12px;
    border: 1px solid var(--line);
    border-radius: var(--r-sm);
    background: var(--paper);
    font-size: 12px;
    white-space: nowrap;
  }

  .nav-link::before {
    display: none;
  }

  .nav-link.is-active {
    border-color: #c3c9e3;
    background: var(--accent-tint);
  }

  .settings-main {
    max-width: none;
  }

  .save-dock {
    position: static;
  }
}

@media (max-width: 700px) {
  .provider-grid,
  .style-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 560px) {
  .settings-section {
    padding: 20px 16px;
  }

  .section-head {
    gap: 10px;
  }

  .section-title {
    font-size: 15px;
  }

  .section-actions {
    flex-direction: column;
    align-items: stretch;
  }

  .section-actions :deep(.el-button) {
    width: 100%;
  }

  .template-actions {
    justify-content: stretch;
  }

  .template-actions :deep(.el-button) {
    width: 100%;
  }

  .save-dock {
    flex-direction: column;
    align-items: stretch;
    gap: 10px;
  }

  .save-dock :deep(.el-button) {
    width: 100%;
  }

  .template-textarea :deep(.el-textarea__inner) {
    min-height: 200px;
    font-size: 11.5px;
  }
}

.embedding-status {
  margin-top: 16px;
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: var(--r-sm);
  background: var(--bg);
}

.embedding-status-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.embedding-status-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-2);
}

.embedding-facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 10px 18px;
  margin: 0;
}

.embedding-facts dt {
  font-size: 10.5px;
  color: var(--faint);
}

.embedding-facts dd {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--ink-2);
  overflow-wrap: anywhere;
}

.embedding-warning,
.embedding-error,
.embedding-hint {
  margin: 10px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--muted);
}

.embedding-error {
  color: var(--seal);
}

.embedding-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 12px;
}

.reindex-result {
  font-size: 11.5px;
  color: var(--muted);
}
</style>
