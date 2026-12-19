import api from './index'

export interface AdvisorReply {
  style: string
  content: string
  reason: string
}

export interface NewTopic {
  content: string
  reason: string
}

export interface MessageCitation {
  id: number
  conversationId?: number | null
  speaker: string
  content: string
  rawTime?: string | null
}

export interface MemoryCitation {
  id: number
  category: string
  content: string
  confidence: number
  score: number
  matchedBy?: string
  sources: MessageCitation[]
}

export interface AdvisorRetrievalInfo {
  requestedMode: string
  effectiveMode: string
  semanticActive: boolean
  semanticReason?: string | null
  candidateCount: number
  memoryCount: number
  latencyMs: number
  intent?: string
  rerankApplied?: boolean
  rerankReason?: string | null
}

export interface AdvisorSuggestResponse {
  replies: AdvisorReply[]
  newTopics: NewTopic[]
  memories?: MemoryCitation[]
  retrieval?: AdvisorRetrievalInfo | null
}

export interface AdvisorSuggestRequest {
  contactId: number
  lastMessage: string
  recentContext?: string[]
  need?: 'auto' | 'chat' | 'fact' | 'reply'
}

export interface AdvisorToolCall {
  tool: string
  args: string
  resultSummary: string
}

export interface ReminderProposal {
  contactId: number
  title: string
  eventTime: string
  remindAt: string
  sourceText?: string | null
}

export interface AdvisorAskResponse {
  answer: string | null
  toolCalls: AdvisorToolCall[]
  reminderProposals: ReminderProposal[]
  error?: string | null
}

export interface AdvisorAskRequest {
  contactId: number
  question: string
}

export async function suggestAdvisor(payload: AdvisorSuggestRequest): Promise<AdvisorSuggestResponse> {
  const res = await api.post('/advisor/suggest', payload)
  return res.data
}

export async function askAdvisor(payload: AdvisorAskRequest): Promise<AdvisorAskResponse> {
  const res = await api.post('/advisor/ask', payload, { timeout: 120000 })
  return res.data
}

// ── Conversation save ────────────────────────────────────────────

export interface ConversationMessage {
  speaker: string   // "self" | contact name
  content: string
  rawTime?: string  // ISO 8601, defaults to now server-side
}

export interface SaveConversationRequest {
  contactId: number
  messages: ConversationMessage[]
}

export interface ConversationSaveResult {
  contactId: number
  contactName: string
  messageCount: number
  messageIds: number[]
}

export interface ConversationSaveResponse {
  taskId: string
  stats: {
    newMessages: number
    duplicates: number
    memoriesExtracted: number
  }
  contacts: ConversationSaveResult[]
}

export async function saveConversation(payload: SaveConversationRequest): Promise<ConversationSaveResponse> {
  const res = await api.post('/import/conversation', payload)
  return res.data
}
