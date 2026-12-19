<template>
  <div class="page advisor-page">
    <header class="advisor-head">
      <div class="head-copy">
        <h1 class="head-title">军师模式</h1>
        <p class="head-sub">把对方刚说的话放进来，结合记忆给回复</p>
      </div>
      <div class="head-actions">
        <span class="style-chip" :title="`当前回复风格：${styleLabel}，可在 AI 设置中调整`">
          <span class="style-chip-key">风格</span>
          {{ styleLabel }}
        </span>
      </div>
    </header>

    <div class="advisor-layout">
      <!-- Contact rail -->
      <aside class="contact-rail" aria-label="联系人">
        <div class="rail-head">
          <span>联系人</span>
          <span class="rail-count tabular">{{ contactOptions.length }}</span>
        </div>

        <div v-if="contactOptions.length > 8" class="rail-search">
          <el-input
            v-model="contactQuery"
            size="small"
            placeholder="筛选联系人"
            :prefix-icon="Search"
            clearable
          />
        </div>

        <ul v-if="filteredContacts.length" class="rail-list">
          <li v-for="c in filteredContacts" :key="c.id">
            <button
              type="button"
              class="rail-item"
              :class="{ 'is-active': selectedContact?.id === c.id }"
              @click="handleContactChange(c)"
            >
              <MonogramAvatar :name="c.name" :size="30" />
              <span class="rail-copy">
                <span class="rail-name">{{ c.name }}</span>
                <span class="rail-meta">{{ platformLabel(c.platform) }}</span>
              </span>
              <span v-if="selectedContact?.id === c.id" class="rail-dot"></span>
            </button>
          </li>
        </ul>
        <p v-else class="rail-empty">
          {{ contactOptions.length ? '没有匹配的联系人' : '还没有联系人，先在首页导入一段聊天。' }}
        </p>
      </aside>

      <!-- Chat panel -->
      <section class="chat-panel">
        <header class="panel-head">
          <template v-if="selectedContact">
            <MonogramAvatar :name="selectedContact.name" :size="32" />
            <div class="panel-id">
              <p class="panel-name">{{ selectedContact.name }}</p>
              <p class="panel-meta">
                {{ platformLabel(selectedContact.platform) }} · 记忆会参与建议
              </p>
            </div>
            <div class="mode-switch" role="tablist" aria-label="军师模式">
              <button
                type="button"
                class="mode-btn"
                :class="{ 'is-active': viewMode === 'reply' }"
                role="tab"
                :aria-selected="viewMode === 'reply'"
                @click="viewMode = 'reply'"
              >
                回复建议
              </button>
              <button
                type="button"
                class="mode-btn"
                :class="{ 'is-active': viewMode === 'ask' }"
                role="tab"
                :aria-selected="viewMode === 'ask'"
                @click="viewMode = 'ask'"
              >
                资料查询
              </button>
            </div>
            <div class="panel-actions">
              <el-button
                v-if="viewMode === 'reply' && messages.length > 0"
                size="small"
                :loading="saving"
                :disabled="saving"
                @click="handleSave"
              >
                保存对话
              </el-button>
              <button
                type="button"
                class="icon-btn"
                title="清空当前对话"
                aria-label="清空当前对话"
                :disabled="viewMode === 'reply' ? isEmptyConversation : askEntries.length === 0 && !askLoading"
                @click="handleClearChat"
              >
                <el-icon :size="15"><RefreshLeft /></el-icon>
              </button>
            </div>
          </template>
          <template v-else>
            <div class="panel-id">
              <p class="panel-name">未选择联系人</p>
              <p class="panel-meta">从联系人里挑一位，开始推演</p>
            </div>
          </template>
        </header>

        <!-- Chat canvas -->
        <div ref="chatArea" class="chat-canvas">
          <template v-if="viewMode === 'reply'">
          <div v-if="messages.length === 0 && !loading" class="chat-empty">
            <svg class="empty-lane" viewBox="0 0 132 60" fill="none" aria-hidden="true">
              <path
                d="M8 46c24 0 24-32 54-32s30 32 62 32"
                stroke="var(--line-strong)"
                stroke-width="1.2"
                stroke-dasharray="3 5"
                stroke-linecap="round"
              />
              <circle cx="8" cy="46" r="2.6" fill="var(--accent)" />
              <circle cx="62" cy="14" r="2.6" fill="var(--seal)" />
              <circle cx="124" cy="46" r="2.6" fill="var(--faint)" />
            </svg>
            <h2 class="empty-title">{{ emptyTitle }}</h2>
            <p class="empty-desc">{{ emptyDesc }}</p>
            <div v-if="selectedContact" class="empty-examples">
              <span class="empty-examples-label">试 着 说</span>
              <div class="example-chips">
                <button
                  v-for="line in EXAMPLE_LINES"
                  :key="line"
                  type="button"
                  class="example-chip"
                  @click="applyDraft(line)"
                >
                  {{ line }}
                </button>
              </div>
            </div>
          </div>

          <div
            v-for="msg in messages"
            :key="msg.id"
            class="msg-row"
            :class="{ 'is-self': msg.speaker === 'self' }"
          >
            <MonogramAvatar v-if="msg.speaker !== 'self'" :name="selectedContact?.name" :size="30" />
            <MonogramAvatar v-else name="我" :size="30" />
            <div class="msg-stack">
              <div
                class="bubble"
                :class="msg.speaker === 'self' ? 'self-bubble' : 'contact-bubble'"
              >
                <p class="bubble-content">{{ msg.content }}</p>
              </div>
              <span class="msg-time tabular">{{ formatTime(msg.rawTime) }}</span>
            </div>
          </div>

          <div v-if="loading" class="msg-row">
            <MonogramAvatar :name="selectedContact?.name" :size="30" />
            <div class="bubble contact-bubble typing-bubble">
              <span class="typing-dots"><span></span><span></span><span></span></span>
            </div>
          </div>
          </template>

          <!-- Ask / read-only tools mode -->
          <template v-else>
            <div v-if="askEntries.length === 0 && !askLoading" class="chat-empty">
              <svg class="empty-lane" viewBox="0 0 132 60" fill="none" aria-hidden="true">
                <path
                  d="M8 46c24 0 24-32 54-32s30 32 62 32"
                  stroke="var(--line-strong)"
                  stroke-width="1.2"
                  stroke-dasharray="3 5"
                  stroke-linecap="round"
                />
                <circle cx="8" cy="46" r="2.6" fill="var(--accent)" />
                <circle cx="62" cy="14" r="2.6" fill="var(--seal)" />
                <circle cx="124" cy="46" r="2.6" fill="var(--faint)" />
              </svg>
              <h2 class="empty-title">查资料、约定和提醒</h2>
              <p class="empty-desc">
                只读查询当前联系人的记忆与已存提醒。创建提醒会先给你看提案，点确认后才会写入。
              </p>
              <div v-if="selectedContact" class="empty-examples">
                <span class="empty-examples-label">试 着 问</span>
                <div class="example-chips">
                  <button
                    v-for="line in ASK_EXAMPLES"
                    :key="line"
                    type="button"
                    class="example-chip"
                    @click="applyDraft(line)"
                  >
                    {{ line }}
                  </button>
                </div>
              </div>
            </div>

            <template v-for="entry in askEntries" :key="entry.id">
              <div class="msg-row is-self">
                <MonogramAvatar name="我" :size="30" />
                <div class="msg-stack">
                  <div class="bubble self-bubble">
                    <p class="bubble-content">{{ entry.question }}</p>
                  </div>
                </div>
              </div>
              <div class="msg-row">
                <MonogramAvatar :name="selectedContact?.name" :size="30" />
                <div class="msg-stack ask-answer-stack">
                  <div class="bubble contact-bubble ask-answer-bubble">
                    <p v-if="entry.error" class="ask-error">{{ entry.error }}</p>
                    <p v-else class="bubble-content">{{ entry.answer }}</p>
                  </div>
                  <div v-if="entry.toolCalls.length" class="ask-tools">
                    <span class="ask-tools-label">调用工具</span>
                    <span
                      v-for="(t, i) in entry.toolCalls"
                      :key="`${i}-${t.tool}`"
                      class="ask-tool-chip"
                      :title="`${t.tool}(${t.args}) → ${t.resultSummary}`"
                    >
                      {{ toolLabel(t.tool) }}
                    </span>
                  </div>
                  <div v-if="entry.proposals.length" class="proposal-list">
                    <article
                      v-for="(p, i) in entry.proposals"
                      :key="`${i}-${p.title}-${p.eventTime}`"
                      class="proposal-card"
                    >
                      <div class="proposal-head">
                        <span class="proposal-title">提醒提案：{{ p.title }}</span>
                        <span
                          class="proposal-badge"
                          :class="{
                            'is-done': entry.proposalState[i] === 'created',
                            'is-muted': entry.proposalState[i] === 'dismissed',
                          }"
                        >
                          {{
                            entry.proposalState[i] === 'created'
                              ? '已创建'
                              : entry.proposalState[i] === 'dismissed'
                                ? '已忽略'
                                : '需确认'
                          }}
                        </span>
                      </div>
                      <p class="proposal-time">
                        事件：{{ formatDateTime(p.eventTime) }} · 提醒：{{ formatDateTime(p.remindAt) }}
                      </p>
                      <p v-if="p.sourceText" class="proposal-source">依据：{{ p.sourceText }}</p>
                      <div class="proposal-actions">
                        <template v-if="entry.proposalState[i] === 'created'">
                          <span class="proposal-result is-created">已创建提醒</span>
                        </template>
                        <template v-else-if="entry.proposalState[i] === 'dismissed'">
                          <span class="proposal-result">已忽略</span>
                        </template>
                        <template v-else>
                          <el-button
                            size="small"
                            type="primary"
                            :loading="creatingProposal === `${entry.id}-${i}`"
                            :disabled="creatingProposal === `${entry.id}-${i}`"
                            @click="confirmProposal(entry, i)"
                          >
                            确认创建
                          </el-button>
                          <el-button size="small" text @click="dismissProposal(entry, i)">
                            忽略
                          </el-button>
                        </template>
                      </div>
                    </article>
                  </div>
                </div>
              </div>
            </template>

            <div v-if="askLoading" class="msg-row">
              <MonogramAvatar :name="selectedContact?.name" :size="30" />
              <div class="bubble contact-bubble typing-bubble">
                <span class="typing-dots"><span></span><span></span><span></span></span>
              </div>
            </div>
          </template>
        </div>

        <!-- Inline error -->
        <div v-if="viewMode === 'reply' && error" class="inline-error" role="alert">
          <el-icon :size="14"><WarningFilled /></el-icon>
          <span class="inline-error-text">{{ error }}</span>
          <button
            type="button"
            class="retry-btn"
            :disabled="!lastContactMessage || loading"
            @click="retrySuggest"
          >
            重试
          </button>
        </div>

        <!-- Suggestions + new topics -->
        <section v-if="viewMode === 'reply' && showSuggestionArea" class="suggest-panel" aria-label="军师建议">
          <template v-if="showSuggestions">
            <div class="suggest-head">
              <span class="suggest-title">军师建议</span>
              <span class="suggest-hint">点击直接采用</span>
            </div>
            <div class="suggest-list">
              <button
                v-for="(s, idx) in visibleSuggestions"
                :key="`${idx}-${s.content}`"
                type="button"
                class="suggest-card"
                @click="handlePickSuggestion(s)"
              >
                <span class="suggest-index tabular">{{ idx + 1 }}</span>
                <span class="suggest-body">
                  <span class="suggest-content">{{ s.content }}</span>
                  <span class="suggest-meta">
                    <span class="style-pill" :style="styleTone(s.style)">{{ s.style }}</span>
                    <span class="suggest-reason">{{ s.reason }}</span>
                  </span>
                </span>
              </button>
            </div>
          </template>

          <div v-if="showNewTopics" class="topics">
            <div class="topics-head">
              <span>换一个话题</span>
              <span class="topics-hint">只填入输入框</span>
            </div>
            <button
              v-for="(t, idx) in newTopics"
              :key="`${idx}-${t.content}`"
              type="button"
              class="topic-row"
              @click="applyTopic(t)"
            >
              <span class="topic-text">{{ t.content }}</span>
              <span class="topic-reason">{{ t.reason }}</span>
              <el-icon class="topic-icon" :size="12"><EditPen /></el-icon>
            </button>
          </div>
        </section>

        <!-- Evidence citations -->
        <section v-if="viewMode === 'reply' && showEvidenceArea" class="evidence-panel" aria-label="参考依据">
          <div class="evidence-head">
            <span class="evidence-title">参考依据</span>
            <span class="evidence-meta">
              {{ intentLabel }} · {{ evidenceModeLabel }}<template v-if="retrieval?.rerankApplied"> · 已重排</template>
              · {{ citations.length }} 条记忆
              <template v-if="retrieval?.rerankReason">
                · {{ retrieval.rerankReason }}
              </template>
              <template v-if="retrieval?.effectiveMode !== 'hybrid' && retrieval?.semanticReason">
                · {{ retrieval.semanticReason }}
              </template>
            </span>
          </div>
          <p v-if="citations.length === 0" class="evidence-empty">
            没有找到可引用的历史记忆，本次建议未参考过往记录。
          </p>
          <ul v-else class="evidence-list">
            <li v-for="c in citations" :key="c.id" class="evidence-item">
              <div class="evidence-row">
                <span class="evidence-id tabular">记忆 #{{ c.id }}</span>
                <span class="evidence-cat">{{ categoryMeta(c.category).label }}</span>
                <span class="evidence-match">{{ matchedByLabel(c.matchedBy) }}</span>
              </div>
              <p class="evidence-content">{{ c.content }}</p>
              <details v-if="c.sources && c.sources.length" class="evidence-sources">
                <summary>引用原文 {{ c.sources.length }} 条</summary>
                <ul class="evidence-source-list">
                  <li v-for="s in c.sources" :key="s.id" class="evidence-source">
                    <div class="evidence-source-meta">
                      <span class="evidence-source-speaker">{{ s.speaker === 'self' ? '我' : s.speaker }}</span>
                      <span class="evidence-source-time tabular">{{ formatDateTime(s.rawTime) }}</span>
                    </div>
                    <p class="evidence-source-text">{{ s.content }}</p>
                  </li>
                </ul>
              </details>
            </li>
          </ul>
        </section>

        <!-- Composer -->
        <footer class="composer">
          <div class="composer-shell" :class="{ 'is-focused': composerFocused }">
            <textarea
              ref="composerRef"
              v-model="inputText"
              class="composer-input"
              rows="2"
              :placeholder="viewMode === 'ask' ? '问关于 TA 的记忆、约定，或说「提醒我…」' : '输入对方说的话…'"
              spellcheck="false"
              :disabled="!selectedContact"
              :aria-label="viewMode === 'ask' ? '输入资料查询问题' : '输入对方说的话'"
              @focus="composerFocused = true"
              @blur="composerFocused = false"
              @keydown.enter.exact.prevent="handleSend"
            ></textarea>
            <div v-if="viewMode === 'reply'" class="need-row" role="group" aria-label="本次需求">
              <span class="need-label">需求</span>
              <button
                v-for="n in NEED_OPTIONS"
                :key="n.value"
                type="button"
                class="need-chip"
                :class="{ 'is-active': need === n.value }"
                :aria-pressed="need === n.value"
                @click="need = n.value"
              >
                {{ n.label }}
              </button>
              <span class="need-hint">{{ needHint }}</span>
            </div>
            <div class="composer-bar">
              <span class="composer-hint">Enter 发送 · Shift+Enter 换行</span>
              <el-button
                type="primary"
                :loading="viewMode === 'ask' ? askLoading : loading"
                :disabled="!canSend"
                @click="handleSend"
              >
                发送
              </el-button>
            </div>
          </div>
        </footer>
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { onBeforeRouteLeave, useRoute } from 'vue-router'
import { EditPen, RefreshLeft, Search, WarningFilled } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '@/api'
import {
  askAdvisor,
  saveConversation,
  suggestAdvisor,
  type AdvisorToolCall,
  type AdvisorRetrievalInfo,
  type AdvisorReply,
  type ConversationMessage,
  type MemoryCitation,
  type NewTopic,
  type ReminderProposal,
} from '@/api/advisor'
import { createReminder } from '@/api/reminders'
import { getAiSettings } from '@/api/settings'
import { categoryMeta, formatDateTime, platformLabel } from '@/utils/presentation'
import MonogramAvatar from '@/components/MonogramAvatar.vue'

// ── Types ──────────────────────────────────────────────────────────

interface ContactOption {
  id: number
  name: string
  platform: string
}

interface ChatMessage {
  id: string
  speaker: string // "self" | contact name
  content: string
  rawTime: Date
}

interface AskEntry {
  id: string
  question: string
  answer: string
  error: string
  toolCalls: AdvisorToolCall[]
  proposals: ReminderProposal[]
  proposalState: Record<number, 'created' | 'dismissed'>
}

// ── Constants ──────────────────────────────────────────────────────

const EXAMPLE_LINES = ['周末有空吗？', '我最近有点累', '你还记得上次说的那件事吗？']
const ASK_EXAMPLES = ['她有什么约定？', '她喜欢吃什么？', '提醒我 12月25日晚上7点给她带咖啡']

const NEED_OPTIONS = [
  { value: 'auto' as const, label: '自动' },
  { value: 'chat' as const, label: '闲聊' },
  { value: 'fact' as const, label: '查事实' },
  { value: 'reply' as const, label: '生成回复' },
]

const INTENT_LABELS: Record<string, string> = {
  chat: '闲聊',
  fact: '查事实',
  reply: '生成回复',
}

const STYLE_LABELS: Record<string, string> = {
  default: '默认',
  humorous: '幽默',
  cute: '可爱',
  gentle: '温柔',
  cool: '高冷',
  tsundere: '傲娇',
}

// Restrained style tones — tints only, never solid dark pills.
const STYLE_TONES: Record<string, { background: string; color: string }> = {
  轻松随性: { background: 'var(--cat-event-tint)', color: 'var(--cat-event)' },
  引用约定: { background: 'var(--accent-tint)', color: 'var(--accent)' },
  关心体贴: { background: 'var(--cat-promise-tint)', color: 'var(--cat-promise)' },
  直接坦率: { background: 'var(--cat-persona-tint)', color: 'var(--cat-persona)' },
  幽默调侃: { background: 'var(--cat-preference-tint)', color: 'var(--cat-preference)' },
}

// ── State ──────────────────────────────────────────────────────────

const route = useRoute()
const contactOptions = ref<ContactOption[]>([])
const selectedContact = ref<ContactOption | null>(null)
const contactQuery = ref('')
const messages = ref<ChatMessage[]>([])
const viewMode = ref<'reply' | 'ask'>('reply')
const askEntries = ref<AskEntry[]>([])
const askLoading = ref(false)
const creatingProposal = ref('')
const currentSuggestions = ref<AdvisorReply[]>([])
const newTopics = ref<NewTopic[]>([])
const citations = ref<MemoryCitation[]>([])
const retrieval = ref<AdvisorRetrievalInfo | null>(null)
const inputText = ref('')
const need = ref<'auto' | 'chat' | 'fact' | 'reply'>('auto')
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const chatArea = ref<HTMLElement | null>(null)
const composerRef = ref<HTMLTextAreaElement | null>(null)
const composerFocused = ref(false)
const advisorStyle = ref('default')
let suggestToken = 0
let askToken = 0

// ── Computed ───────────────────────────────────────────────────────

const filteredContacts = computed(() => {
  const q = contactQuery.value.trim().toLowerCase()
  if (!q) return contactOptions.value
  return contactOptions.value.filter(
    (c) => c.name.toLowerCase().includes(q) || platformLabel(c.platform).includes(q)
  )
})

const styleLabel = computed(() => STYLE_LABELS[advisorStyle.value] || '默认')

const lastContactMessage = computed(() => {
  for (let i = messages.value.length - 1; i >= 0; i--) {
    if (messages.value[i]!.speaker !== 'self') return messages.value[i]!
  }
  return null
})

const showSuggestions = computed(() => currentSuggestions.value.length > 0 && !loading.value)
const visibleSuggestions = computed(() => currentSuggestions.value.slice(0, 3))
const showNewTopics = computed(() => newTopics.value.length > 0 && !loading.value)
const showSuggestionArea = computed(() => showSuggestions.value || showNewTopics.value)
const showEvidenceArea = computed(
  () => !loading.value && retrieval.value !== null && (showSuggestionArea.value || citations.value.length > 0)
)
const evidenceModeLabel = computed(() => {
  const mode = retrieval.value?.effectiveMode
  if (mode === 'hybrid') return '混合检索'
  if (mode === 'semantic') return '语义检索'
  if (!retrieval.value?.semanticActive) return '仅全文检索'
  return '全文检索'
})

const intentLabel = computed(() => {
  const intent = retrieval.value?.intent
  return intent ? (INTENT_LABELS[intent] || '生成回复') : '生成回复'
})

const needHint = computed(() => {
  if (need.value === 'chat') return '轻松接话，不强行翻记忆'
  if (need.value === 'fact') return '准确查证，需要在设置开启重排'
  if (need.value === 'reply') return '结合记忆生成回复'
  return '自动识别闲聊 / 查事实 / 生成回复'
})

function matchedByLabel(matchedBy?: string): string {
  if (matchedBy === 'fulltext+semantic') return '全文 + 语义'
  if (matchedBy === 'semantic') return '语义命中'
  if (matchedBy === 'fulltext') return '全文命中'
  return '融合命中'
}

const canSend = computed(
  () =>
    selectedContact.value !== null &&
    inputText.value.trim().length > 0 &&
    !loading.value &&
    !askLoading.value
)

const isEmptyConversation = computed(
  () =>
    messages.value.length === 0 &&
    askEntries.value.length === 0 &&
    currentSuggestions.value.length === 0 &&
    newTopics.value.length === 0 &&
    !inputText.value.trim()
)

const emptyTitle = computed(() => {
  if (contactOptions.value.length === 0) return '还没有可以推演的联系人'
  if (!selectedContact.value) return '先选一位联系人'
  return '把对方刚说的话放进来'
})

const emptyDesc = computed(() => {
  if (contactOptions.value.length === 0) {
    return '先在首页导入一段聊天。联系人和记忆会出现在这里，军师才有话可接。'
  }
  if (!selectedContact.value) {
    return '从联系人里挑一位，军师会带着你和 TA 的历史记忆一起想，再接下一句。'
  }
  return `军师会翻出你和「${selectedContact.value.name}」的记忆，给几条能直接发出去的回复。`
})

// ── Lifecycle ──────────────────────────────────────────────────────

onMounted(async () => {
  try {
    const res = await api.get<ContactOption[]>('/contacts')
    contactOptions.value = res.data || []
  } catch {
    // contacts API unavailable — leave options empty
  }

  selectContactFromQuery()
  if (!selectedContact.value && contactOptions.value.length > 0) {
    switchTo(contactOptions.value[0]!)
  }

  try {
    const settings = await getAiSettings()
    advisorStyle.value = settings.advisorStyle || 'default'
  } catch {
    advisorStyle.value = 'default'
  }
})

onBeforeRouteLeave(async () => {
  if (messages.value.length === 0 && askEntries.value.length === 0) return true
  try {
    await ElMessageBox.confirm(
      '当前对话未保存，离开将清空聊天记录。确定离开？',
      '提示',
      { confirmButtonText: '确定', cancelButtonText: '取消', type: 'warning' }
    )
    return true
  } catch {
    return false
  }
})

// ── Helpers ────────────────────────────────────────────────────────

function uid(): string {
  return Date.now().toString(36) + Math.random().toString(36).slice(2, 8)
}

function formatTime(d: Date): string {
  const h = d.getHours().toString().padStart(2, '0')
  const m = d.getMinutes().toString().padStart(2, '0')
  return `${h}:${m}`
}

async function scrollToBottom() {
  await nextTick()
  if (chatArea.value) {
    chatArea.value.scrollTop = chatArea.value.scrollHeight
  }
}

function buildRecentContext(): string[] {
  return messages.value.map(
    (m) => `${m.speaker === 'self' ? '我' : selectedContact.value!.name}: ${m.content}`
  )
}

function styleTone(style: string) {
  return STYLE_TONES[style] || { background: 'var(--wash)', color: 'var(--muted)' }
}

function toolLabel(tool: string): string {
  const labels: Record<string, string> = {
    search_contact_memories: '记忆检索',
    list_contact_agreements: '约定与提醒',
    get_contact_profile: '联系人资料',
    propose_reminder: '生成提醒提案',
  }
  return labels[tool] || tool
}

// Deep link from ContactDetailView: /advisor?contactId=123
function selectContactFromQuery() {
  const raw = route.query.contactId
  const value = Array.isArray(raw) ? raw[0] : raw
  if (!value) return
  const id = Number(value)
  if (!Number.isFinite(id)) return
  const found = contactOptions.value.find((c) => c.id === id)
  if (found) selectedContact.value = found
}

function resetConversation() {
  suggestToken++
  askToken++
  loading.value = false
  askLoading.value = false
  creatingProposal.value = ''
  messages.value = []
  askEntries.value = []
  currentSuggestions.value = []
  newTopics.value = []
  citations.value = []
  retrieval.value = null
  inputText.value = ''
  error.value = ''
}

function switchTo(contact: ContactOption) {
  selectedContact.value = contact
  resetConversation()
  scrollToBottom()
}

// ── Actions ────────────────────────────────────────────────────────

// Contact switching keeps the unsaved-conversation confirmation. The
// selection is only applied after confirmation, so cancelling naturally
// leaves the previous contact in place.
function handleContactChange(next: ContactOption) {
  if (next.id === selectedContact.value?.id) return
  if (messages.value.length > 0 || askEntries.value.length > 0) {
    ElMessageBox.confirm(
      '当前对话未保存，切换联系人将清空聊天记录。确定切换？',
      '提示',
      { confirmButtonText: '确定', cancelButtonText: '取消', type: 'warning' }
    )
      .then(() => switchTo(next))
      .catch(() => {
        // user cancelled — keep the current contact selected
      })
  } else {
    switchTo(next)
  }
}

async function fetchSuggestions(lastMessage: string) {
  if (!selectedContact.value) return
  const contact = selectedContact.value
  const token = ++suggestToken
  loading.value = true
  error.value = ''
  try {
    const result = await suggestAdvisor({
      contactId: contact.id,
      lastMessage,
      recentContext: buildRecentContext(),
      need: need.value,
    })
    if (token !== suggestToken) return
    currentSuggestions.value = result.replies || []
    newTopics.value = result.newTopics || []
    citations.value = result.memories || []
    retrieval.value = result.retrieval || null
    if (currentSuggestions.value.length === 0 && newTopics.value.length === 0) {
      ElMessage.info('没有生成回复建议')
    }
  } catch (e: any) {
    if (token !== suggestToken) return
    error.value = e?.response?.data?.message || e?.message || '请求失败'
    currentSuggestions.value = []
    newTopics.value = []
    citations.value = []
    retrieval.value = null
  } finally {
    if (token === suggestToken) {
      loading.value = false
      await scrollToBottom()
    }
  }
}

async function handleSend() {
  if (!canSend.value || !selectedContact.value) return

  const content = inputText.value.trim()
  inputText.value = ''

  if (viewMode.value === 'ask') {
    await scrollToBottom()
    await askQuestion(content)
    return
  }

  currentSuggestions.value = []
  newTopics.value = []
  error.value = ''

  messages.value.push({
    id: uid(),
    speaker: selectedContact.value.name,
    content,
    rawTime: new Date(),
  })
  await scrollToBottom()
  await fetchSuggestions(content)
}

async function askQuestion(question: string) {
  if (!selectedContact.value) return
  const contact = selectedContact.value
  const token = ++askToken
  askLoading.value = true
  try {
    const result = await askAdvisor({ contactId: contact.id, question })
    if (token !== askToken) return
    askEntries.value.push({
      id: uid(),
      question,
      answer: result.answer || '',
      error: result.error || '',
      toolCalls: result.toolCalls || [],
      proposals: result.reminderProposals || [],
      proposalState: {},
    })
  } catch (e: any) {
    if (token !== askToken) return
    askEntries.value.push({
      id: uid(),
      question,
      answer: '',
      error: e?.response?.data?.message || e?.message || '查询失败',
      toolCalls: [],
      proposals: [],
      proposalState: {},
    })
  } finally {
    if (token === askToken) {
      askLoading.value = false
      await scrollToBottom()
    }
  }
}

async function confirmProposal(entry: AskEntry, index: number) {
  if (!selectedContact.value) return
  const proposal = entry.proposals[index]
  if (!proposal) return
  if (new Date(proposal.eventTime).getTime() <= Date.now()) {
    ElMessage.warning('事件时间已过去，请重新提问生成新的提案')
    return
  }
  if (new Date(proposal.remindAt).getTime() <= Date.now()) {
    ElMessage.warning('提醒时间已过，请重新提问生成新的提案')
    return
  }
  const key = `${entry.id}-${index}`
  creatingProposal.value = key
  try {
    await createReminder({
      contactId: proposal.contactId,
      title: proposal.title,
      eventTime: proposal.eventTime,
      remindAt: proposal.remindAt,
    })
    entry.proposalState[index] = 'created'
    ElMessage.success('提醒已创建，可在提醒页查看')
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.error || e?.response?.data?.message || e?.message || '创建提醒失败')
  } finally {
    if (creatingProposal.value === key) creatingProposal.value = ''
  }
}

function dismissProposal(entry: AskEntry, index: number) {
  entry.proposalState[index] = 'dismissed'
}

// Retry requests suggestions for the last contact message again, without
// appending a duplicate chat message.
async function retrySuggest() {
  const last = lastContactMessage.value
  if (!last || !selectedContact.value || loading.value) return
  await fetchSuggestions(last.content)
}

function handlePickSuggestion(s: AdvisorReply) {
  messages.value.push({
    id: uid(),
    speaker: 'self',
    content: s.content,
    rawTime: new Date(),
  })
  currentSuggestions.value = []
  newTopics.value = []
  error.value = ''
  scrollToBottom()
}

function applyDraft(text: string) {
  inputText.value = text
  nextTick(() => composerRef.value?.focus())
}

// New topics only fill the composer — they never send.
function applyTopic(topic: NewTopic) {
  applyDraft(topic.content)
}

async function handleClearChat() {
  if (
    viewMode.value === 'ask'
      ? askEntries.value.length === 0 && !askLoading.value
      : isEmptyConversation.value
  ) {
    return
  }
  try {
    await ElMessageBox.confirm('清空当前对话？已输入的内容不会保存。', '清空对话', {
      confirmButtonText: '清空',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  resetConversation()
}

async function handleSave() {
  if (!selectedContact.value || messages.value.length === 0) return

  saving.value = true
  try {
    const convMessages: ConversationMessage[] = messages.value.map((m) => ({
      speaker: m.speaker === 'self' ? 'self' : selectedContact.value!.name,
      content: m.content,
      rawTime: m.rawTime.toISOString(),
    }))

    const result = await saveConversation({
      contactId: selectedContact.value.id,
      messages: convMessages,
    })

    const saved = result.stats.newMessages
    const dup = result.stats.duplicates
    ElMessage.success(`已保存 ${saved} 条消息${dup > 0 ? `（${dup} 条重复已跳过）` : ''}`)

    await ElMessageBox.confirm(
      `已保存 ${saved} 条消息到记忆库。是否清空当前聊天？`,
      '保存成功',
      { confirmButtonText: '清空继续', cancelButtonText: '保留', type: 'success' }
    )
    resetConversation()
    nextTick(() => composerRef.value?.focus())
  } catch (e: any) {
    // "cancel" / "close" come from the post-save clear dialog, not a failed save.
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e?.response?.data?.message || e?.message || '保存失败')
    }
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
/* ── Frame: a full-height work surface, not a scrolling page ── */

.advisor-page {
  height: 100dvh;
  padding: 24px 44px 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.advisor-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  min-height: 52px;
  flex-shrink: 0;
  margin-bottom: 14px;
}

.head-copy {
  min-width: 0;
}

.head-title {
  font-size: 22px;
  font-weight: 650;
  line-height: 1.15;
  letter-spacing: -0.03em;
  color: var(--ink);
}

.head-sub {
  margin-top: 3px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.style-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 26px;
  padding: 0 10px;
  border: 1px solid var(--line-strong);
  border-radius: 99px;
  color: var(--ink-2);
  font-size: 11px;
  font-weight: 550;
  letter-spacing: 0.02em;
  white-space: nowrap;
}

.style-chip-key {
  font-size: 9.5px;
  font-weight: 600;
  letter-spacing: 0.1em;
  color: var(--faint);
}

.advisor-layout {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: 220px minmax(0, 1fr);
  gap: 20px;
}

/* ── Contact rail ──────────────────────────────────────────── */

.contact-rail {
  display: flex;
  flex-direction: column;
  min-height: 0;
  padding-top: 2px;
}

.rail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 8px 9px;
  border-bottom: 1px solid var(--line-strong);
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--muted);
}

.rail-count {
  color: var(--faint);
  font-weight: 500;
}

.rail-search {
  margin-top: 8px;
}

.rail-search :deep(.el-input__wrapper) {
  background: transparent;
  box-shadow: none;
  padding-left: 0;
}

.rail-search :deep(.el-input__wrapper:hover),
.rail-search :deep(.el-input__wrapper.is-focus) {
  background: transparent;
  box-shadow: none;
}

.rail-search :deep(.el-input__inner) {
  font-size: 12px;
}

.rail-list {
  flex: 1;
  min-height: 0;
  margin: 8px 0 0;
  padding: 0 0 6px;
  list-style: none;
  overflow-y: auto;
}

.rail-item {
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  padding: 7px 8px;
  margin-bottom: 2px;
  border: 1px solid transparent;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--ink-2);
  text-align: left;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease;
}

.rail-item:hover {
  background: var(--wash);
}

.rail-item.is-active {
  background: var(--paper);
  border-color: rgba(45, 63, 158, 0.38);
}

.rail-copy {
  display: flex;
  flex-direction: column;
  min-width: 0;
  flex: 1;
}

.rail-name {
  font-size: 12.5px;
  font-weight: 550;
  color: var(--ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.rail-meta {
  margin-top: 1px;
  font-size: 10px;
  color: var(--faint);
}

.rail-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--accent);
  flex-shrink: 0;
}

.rail-empty {
  padding: 14px 8px;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--faint);
}

/* ── Chat panel ────────────────────────────────────────────── */

.chat-panel {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--surface);
  border: 1px solid var(--line-strong);
  border-radius: var(--r-lg);
  overflow: hidden;
}

.panel-head {
  display: flex;
  align-items: center;
  gap: 10px;
  height: 54px;
  flex-shrink: 0;
  padding: 0 14px 0 16px;
  background: var(--paper);
  border-bottom: 1px solid var(--line);
}

.panel-id {
  flex: 1;
  min-width: 0;
}

.panel-name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.panel-meta {
  margin-top: 1px;
  font-size: 10.5px;
  color: var(--faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.panel-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.mode-switch {
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 2px;
  border: 1px solid var(--line);
  border-radius: 99px;
  background: var(--paper);
  flex-shrink: 0;
}

.mode-btn {
  height: 24px;
  padding: 0 9px;
  border: 0;
  border-radius: 99px;
  background: transparent;
  color: var(--muted);
  font-size: 11px;
  line-height: 1;
  cursor: pointer;
  white-space: nowrap;
  transition: background-color 0.15s ease, color 0.15s ease;
}

.mode-btn:hover {
  color: var(--ink-2);
}

.mode-btn.is-active {
  background: var(--surface);
  color: var(--ink);
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(27, 26, 22, 0.08);
}

.icon-btn {
  display: grid;
  place-items: center;
  width: 30px;
  height: 30px;
  padding: 0;
  border: 1px solid var(--line);
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--muted);
  cursor: pointer;
  transition: background-color 0.15s ease, color 0.15s ease;
}

.icon-btn:hover:not(:disabled) {
  background: var(--wash);
  color: var(--ink);
}

.icon-btn:disabled {
  opacity: 0.4;
  cursor: default;
}

/* ── Chat canvas ───────────────────────────────────────────── */

.chat-canvas {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 20px;
  background: var(--bg);
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.chat-canvas::-webkit-scrollbar {
  width: 8px;
}

.chat-canvas::-webkit-scrollbar-thumb {
  background: rgba(27, 26, 22, 0.14);
  border: 2px solid var(--bg);
  border-radius: 99px;
}

/* Empty */

.chat-empty {
  margin: auto;
  max-width: 400px;
  padding: 16px;
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
}

.empty-lane {
  width: 132px;
  height: 60px;
  margin-bottom: 12px;
}

.empty-title {
  font-size: 16px;
  font-weight: 620;
  letter-spacing: -0.015em;
  color: var(--ink);
}

.empty-desc {
  margin-top: 6px;
  font-size: 12.5px;
  line-height: 1.75;
  color: var(--muted);
  text-wrap: pretty;
}

.empty-examples {
  width: 100%;
  margin-top: 18px;
}

.empty-examples-label {
  display: block;
  margin-bottom: 7px;
  font-size: 9.5px;
  font-weight: 600;
  letter-spacing: 0.16em;
  color: var(--faint);
}

.example-chips {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 6px;
}

.example-chip {
  min-height: 32px;
  padding: 5px 11px;
  border: 1px solid var(--line-strong);
  border-radius: var(--r-sm);
  background: var(--paper);
  color: var(--ink-2);
  font-size: 12px;
  line-height: 1.4;
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease, background-color 0.15s ease;
}

.example-chip:hover {
  border-color: var(--accent);
  background: var(--accent-tint);
  color: var(--accent);
}

/* Messages */

.msg-row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
}

/* ── Ask / tools mode ─────────────────────────────────────── */

.ask-answer-stack {
  max-width: min(82%, 640px);
}

.ask-answer-bubble {
  max-width: 100%;
}

.ask-error {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--seal);
}

.ask-tools {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
  margin-top: 6px;
}

.ask-tools-label {
  font-size: 10px;
  letter-spacing: 0.05em;
  color: var(--faint);
}

.ask-tool-chip {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  border: 1px solid var(--line);
  border-radius: 99px;
  background: var(--paper);
  color: var(--muted);
  font-size: 10px;
  white-space: nowrap;
}

.proposal-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 8px;
}

.proposal-card {
  padding: 10px 12px;
  border: 1px solid var(--line-strong);
  border-radius: var(--r-md);
  background: var(--surface);
}

.proposal-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.proposal-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink);
  overflow-wrap: anywhere;
}

.proposal-badge {
  flex-shrink: 0;
  padding: 1px 7px;
  border-radius: 99px;
  background: var(--cat-promise-tint);
  color: var(--cat-promise);
  font-size: 10px;
  font-weight: 600;
}

.proposal-badge.is-done {
  background: var(--accent-tint);
  color: var(--accent);
}

.proposal-badge.is-muted {
  background: var(--wash);
  color: var(--muted);
}

.proposal-time {
  margin-top: 5px;
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--ink-2);
  font-variant-numeric: tabular-nums;
}

.proposal-source {
  margin-top: 3px;
  font-size: 11px;
  line-height: 1.55;
  color: var(--muted);
  overflow-wrap: anywhere;
}

.proposal-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
}

.proposal-result {
  font-size: 11.5px;
  color: var(--muted);
}

.proposal-result.is-created {
  color: var(--cat-promise);
  font-weight: 600;
}

.msg-row.is-self {
  flex-direction: row-reverse;
}

.msg-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  min-width: 0;
  max-width: 72%;
}

.msg-row.is-self .msg-stack {
  align-items: flex-end;
}

.bubble {
  min-width: 0;
  padding: 9px 13px;
  border-radius: 12px;
}

.contact-bubble {
  background: var(--paper);
  border: 1px solid var(--line);
  border-bottom-left-radius: 4px;
  color: var(--ink);
}

.self-bubble {
  background: var(--accent);
  border: 1px solid var(--accent);
  border-bottom-right-radius: 4px;
  color: var(--paper);
}

.bubble-content {
  margin: 0;
  font-size: 14.5px;
  line-height: 1.65;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.msg-time {
  display: block;
  margin-top: 4px;
  font-size: 10px;
  font-variant-numeric: tabular-nums;
  color: var(--faint);
}

/* Typing */

.typing-bubble {
  display: flex;
  align-items: center;
  min-height: 34px;
  padding: 8px 14px;
}

.typing-dots {
  display: inline-flex;
  gap: 4px;
}

.typing-dots span {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--faint);
  animation: typing 1.3s infinite ease-in-out;
}

.typing-dots span:nth-child(2) {
  animation-delay: 0.18s;
}

.typing-dots span:nth-child(3) {
  animation-delay: 0.36s;
}

@keyframes typing {
  0%,
  60%,
  100% {
    transform: translateY(0);
    opacity: 0.35;
  }
  30% {
    transform: translateY(-4px);
    opacity: 1;
  }
}

/* ── Inline error ──────────────────────────────────────────── */

.inline-error {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
  padding: 8px 14px;
  border-top: 1px solid rgba(178, 58, 46, 0.16);
  background: var(--danger-tint);
  color: #8f2f25;
  font-size: 12px;
}

.inline-error :deep(.el-icon) {
  flex-shrink: 0;
}

.inline-error-text {
  flex: 1;
  min-width: 0;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.retry-btn {
  flex-shrink: 0;
  min-height: 28px;
  padding: 3px 10px;
  border: 1px solid rgba(178, 58, 46, 0.35);
  border-radius: var(--r-xs);
  background: var(--paper);
  color: var(--danger);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
}

.retry-btn:hover:not(:disabled) {
  border-color: var(--danger);
}

.retry-btn:disabled {
  opacity: 0.5;
  cursor: default;
}

/* ── Suggestion panel ──────────────────────────────────────── */

.suggest-panel {
  flex-shrink: 0;
  max-height: 52%;
  overflow-y: auto;
  padding: 12px 16px 14px;
  background: var(--paper);
  border-top: 1px solid var(--line-strong);
}

.suggest-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 8px;
}

.suggest-title {
  font-size: 10.5px;
  font-weight: 650;
  letter-spacing: 0.1em;
  color: var(--muted);
}

.suggest-hint {
  font-size: 10px;
  color: var(--faint);
}

.suggest-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.suggest-card {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  width: 100%;
  padding: 9px 11px;
  border: 1px solid var(--line);
  border-radius: var(--r-sm);
  background: var(--surface);
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease, transform 0.15s ease;
}

.suggest-card:hover {
  border-color: rgba(45, 63, 158, 0.4);
  background: var(--paper);
  transform: translateY(-1px);
}

.suggest-index {
  display: grid;
  place-items: center;
  width: 20px;
  height: 20px;
  flex-shrink: 0;
  margin-top: 1px;
  border-radius: var(--r-xs);
  background: var(--accent-tint);
  color: var(--accent);
  font-size: 10.5px;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}

.suggest-body {
  display: block;
  flex: 1;
  min-width: 0;
}

.suggest-content {
  display: block;
  font-size: 15px;
  line-height: 1.6;
  color: var(--ink);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.suggest-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 5px;
  min-width: 0;
}

.style-pill {
  flex-shrink: 0;
  padding: 1px 6px;
  border: 1px solid rgba(27, 26, 22, 0.08);
  border-radius: 3px;
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.02em;
}

.suggest-reason {
  flex: 1;
  min-width: 0;
  font-size: 11.5px;
  color: var(--faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* New topics */

.topics {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--line);
}

.topics:first-child {
  margin-top: 0;
  padding-top: 0;
  border-top: 0;
}

.topics-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 2px;
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--muted);
}

.topics-hint {
  font-size: 10px;
  font-weight: 400;
  letter-spacing: 0;
  color: var(--faint);
}

.topic-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-height: 30px;
  padding: 5px 4px;
  border: 0;
  border-radius: var(--r-xs);
  background: transparent;
  text-align: left;
  cursor: pointer;
}

.topic-row:hover {
  background: var(--wash);
}

.topic-row:hover .topic-text {
  color: var(--accent);
}

.topic-text {
  flex: 1;
  min-width: 0;
  font-size: 12.5px;
  color: var(--ink-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  transition: color 0.15s ease;
}

.topic-reason {
  flex-shrink: 0;
  max-width: 42%;
  font-size: 10.5px;
  color: var(--faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.topic-icon {
  flex-shrink: 0;
  color: var(--faint);
}

/* ── Evidence citations ────────────────────────────────────── */

.evidence-panel {
  flex-shrink: 0;
  max-height: 26%;
  overflow-y: auto;
  padding: 10px 16px 12px;
  background: var(--bg);
  border-top: 1px solid var(--line);
}

.evidence-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 6px;
}

.evidence-title {
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--muted);
}

.evidence-meta {
  font-size: 10.5px;
  color: var(--faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.evidence-empty {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--muted);
}

.evidence-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.evidence-item {
  padding: 8px 10px;
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: var(--r-xs);
}

.evidence-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 10.5px;
  color: var(--faint);
}

.evidence-id {
  font-weight: 600;
  color: var(--ink-2);
}

.evidence-cat,
.evidence-match {
  padding: 1px 6px;
  border-radius: var(--r-xs);
  background: var(--wash);
  color: var(--muted);
}

.evidence-content {
  margin: 4px 0 0;
  font-size: 12.5px;
  line-height: 1.65;
  color: var(--ink-2);
  overflow-wrap: anywhere;
}

.evidence-sources {
  margin-top: 6px;
  font-size: 11px;
  color: var(--muted);
}

.evidence-sources summary {
  cursor: pointer;
  color: var(--accent);
}

.evidence-source-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin: 6px 0 0;
  padding: 0;
  list-style: none;
}

.evidence-source {
  padding: 6px 8px;
  border-left: 2px solid var(--line-strong);
  background: var(--bg);
}

.evidence-source-meta {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.evidence-source-speaker {
  font-weight: 600;
  color: var(--ink-2);
}

.evidence-source-time {
  font-size: 10px;
  color: var(--faint);
}

.evidence-source-text {
  margin: 2px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--ink-2);
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

/* ── Composer ──────────────────────────────────────────────── */

.composer {
  flex-shrink: 0;
  padding: 12px 16px 14px;
  background: var(--paper);
  border-top: 1px solid var(--line);
}

.composer-shell {
  border: 1px solid var(--line-strong);
  border-radius: var(--r-md);
  background: var(--surface);
  transition: border-color 0.15s ease, box-shadow 0.15s ease, background-color 0.15s ease;
}

.composer-shell.is-focused {
  border-color: rgba(45, 63, 158, 0.55);
  background: var(--paper);
  box-shadow: 0 0 0 3px var(--accent-tint);
}

.composer-input {
  display: block;
  width: 100%;
  min-height: 46px;
  padding: 10px 12px 2px;
  border: 0;
  background: transparent;
  outline: none;
  resize: none;
  color: var(--ink);
  font-family: var(--font-sans);
  font-size: 14.5px;
  line-height: 1.6;
}

.composer-input::placeholder {
  color: var(--faint);
}

.composer-input:disabled {
  color: var(--faint);
  cursor: default;
}

.composer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 4px 8px 8px 12px;
}

.need-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  padding: 4px 10px 0 12px;
}

.need-label {
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--faint);
  margin-right: 2px;
}

.need-chip {
  height: 23px;
  padding: 0 9px;
  border: 1px solid var(--line);
  border-radius: 99px;
  background: transparent;
  color: var(--muted);
  font-size: 11px;
  line-height: 1;
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease, background-color 0.15s ease;
}

.need-chip:hover {
  border-color: var(--line-strong);
  color: var(--ink-2);
}

.need-chip.is-active {
  border-color: rgba(45, 63, 158, 0.45);
  background: var(--accent-tint);
  color: var(--accent);
  font-weight: 600;
}

.need-hint {
  margin-left: auto;
  font-size: 10px;
  color: var(--faint);
}

.composer-hint {
  font-size: 10px;
  letter-spacing: 0.01em;
  color: var(--faint);
}

/* ── Responsive: mobile work surface ───────────────────────── */

@media (max-width: 960px) {
  .advisor-page {
    height: calc(
      100dvh - var(--mobile-bar-h) - var(--mobile-tabs-h) - env(safe-area-inset-bottom)
    );
    padding: 12px 14px 0;
  }

  .advisor-head {
    min-height: 40px;
    gap: 10px;
    margin-bottom: 10px;
  }

  .head-title {
    font-size: 18px;
  }

  .head-sub {
    display: none;
  }

  .head-actions {
    gap: 6px;
  }

  /* Save lives in the panel header on mobile. */
  .head-actions :deep(.el-button) {
    display: none;
  }

  .advisor-layout {
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: auto minmax(0, 1fr);
    gap: 10px;
  }

  .contact-rail {
    min-height: 0;
    padding-top: 0;
  }

  .rail-head,
  .rail-search {
    display: none;
  }

  .rail-list {
    display: flex;
    flex: none;
    gap: 6px;
    margin: 0;
    padding: 0 0 2px;
    overflow-x: auto;
    overflow-y: hidden;
    scrollbar-width: none;
  }

  .rail-list::-webkit-scrollbar {
    display: none;
  }

  .rail-item {
    width: auto;
    flex-shrink: 0;
    min-height: 40px;
    margin-bottom: 0;
    padding: 5px 10px 5px 5px;
    background: var(--paper);
    border-color: var(--line);
  }

  .rail-item.is-active {
    background: var(--accent-tint);
    border-color: rgba(45, 63, 158, 0.4);
  }

  .rail-copy {
    flex-direction: row;
    align-items: center;
    gap: 6px;
  }

  .rail-name {
    font-size: 12px;
  }

  .rail-meta,
  .rail-dot {
    display: none;
  }

  .rail-empty {
    padding: 10px 0;
  }

  .panel-head {
    height: 50px;
    gap: 8px;
    padding: 0 10px 0 12px;
  }

  .panel-meta {
    font-size: 10px;
  }

  .panel-actions :deep(.el-button) {
    min-height: 40px;
    padding: 0 12px;
  }

  .icon-btn {
    width: 40px;
    height: 40px;
  }

  .chat-canvas {
    padding: 14px 12px;
    gap: 12px;
  }

  .msg-stack {
    max-width: 86%;
  }

  .bubble-content {
    font-size: 15px;
  }

  .example-chip {
    min-height: 40px;
  }

  .retry-btn {
    min-height: 40px;
  }

  .suggest-panel {
    max-height: 48%;
    padding: 10px 12px 12px;
  }

  .suggest-card {
    padding: 8px 10px;
  }

  .suggest-content {
    font-size: 14.5px;
  }

  .topic-row {
    min-height: 40px;
  }

  .composer {
    padding: 10px;
  }

  .composer-bar {
    padding: 2px 6px 6px 10px;
  }

  .need-row {
    padding: 4px 8px 0 10px;
  }

  .need-hint {
    display: none;
  }

  .composer-bar :deep(.el-button) {
    min-height: 40px;
    padding: 0 18px;
  }
}

@media (max-width: 380px) {
  .style-chip {
    padding: 0 8px;
  }

  .style-chip-key {
    display: none;
  }
}
</style>
