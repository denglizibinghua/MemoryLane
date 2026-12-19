import api from './index'

export interface AiSettings {
  provider: string
  apiKey: string
  apiBase: string
  model: string
  temperature: number
  embeddingEnabled: boolean
  embeddingProvider: string
  embeddingModel: string
  embeddingApiBase?: string
  embeddingApiKey?: string
  advisorStyle: string
  factRerankEnabled: boolean
}

export interface ProviderInfo {
  key: string
  name: string
  description: string
  defaultModel: string
  defaultBaseUrl: string
  needsApiKey: boolean
}

export interface AiSettingsResponse extends Omit<AiSettings, 'embeddingApiKey'> {
  providers: ProviderInfo[]
  embeddingActive: boolean
  embeddingModelKey?: string | null
  embeddingApiKey?: string | null
  embeddingKeySource?: 'custom' | 'chat' | 'none'
  embeddingProviders: ProviderInfo[]
}

export interface EmbeddingTestResult {
  success: boolean
  message: string
  dimension?: number
  modelKey?: string
  latencyMs?: number
}

export async function getAiSettings(): Promise<AiSettingsResponse> {
  const res = await api.get('/settings/ai')
  return res.data
}

export async function updateAiSettings(settings: AiSettings): Promise<AiSettingsResponse> {
  const res = await api.put('/settings/ai', settings)
  return res.data
}

export async function testAiConnection(settings: AiSettings): Promise<{ success: boolean; message: string }> {
  const res = await api.post('/settings/ai/test', settings)
  return res.data
}

export async function testEmbeddingConnection(settings: AiSettings): Promise<EmbeddingTestResult> {
  const res = await api.post('/settings/embedding/test', settings, { timeout: 60000 })
  return res.data
}

// --- Prompt Templates ---

export interface PromptTemplateMeta {
  key: string
  name: string
  description: string
  isBuiltin: boolean
  content: string
}

export async function getPromptTemplates(): Promise<Record<string, PromptTemplateMeta>> {
  const res = await api.get('/settings/prompts')
  return res.data
}

export async function updatePromptTemplates(updates: Record<string, string>): Promise<Record<string, string>> {
  const res = await api.put('/settings/prompts', updates)
  return res.data
}

// --- OCR Status ---

export interface OcrStatus {
  tesseractAvailable: boolean
  unavailableReason?: string | null
  fallbackEnabled: boolean
}

export async function getOcrStatus(): Promise<OcrStatus> {
  const res = await api.get('/settings/ocr-status')
  return res.data
}

// --- Embedding status / backfill ---

export interface EmbeddingStatus {
  enabled: boolean
  active: boolean
  modelKey: string | null
  dimension: number | null
  lastError: string | null
  totalValidMemories: number
  totalMemories: number
  validWithCurrentVector: number
  validWithStaleVector: number
  validMissingVector: number
  vectorExtensionVersion: string | null
  embeddingColumnType: string | null
  vectorColumnPresent: boolean
  reason: string | null
}

export interface ReindexResult {
  generated: number
  skipped: number
  failed: number
  processed: number
  remaining: number
  total: number
  limit: number | null
  modelKey: string | null
  dimension: number | null
  elapsedMs: number
  aborted: boolean
  abortReason: string | null
  errors: string[]
}

export async function getEmbeddingStatus(): Promise<EmbeddingStatus> {
  const res = await api.get('/settings/embedding-status')
  return res.data
}

export async function reindexEmbeddings(limit?: number): Promise<ReindexResult> {
  const res = await api.post('/settings/reindex-embeddings', null, {
    params: limit && limit > 0 ? { limit } : undefined,
    timeout: 300000,
  })
  return res.data
}
