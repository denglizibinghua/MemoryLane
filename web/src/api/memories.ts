import api from './index'
import type { Memory } from '@/stores/memories'

export interface MemoryMutationResult {
  memory: Memory
  embeddingStatus?: string | null
  embeddingError?: string | null
}

export interface CreateMemoryPayload {
  contactId: number
  category: string
  content: string
  eventTime: string | null
}

export interface UpdateMemoryPayload {
  category: string
  content: string
  eventTime: string | null
}

export async function createMemory(payload: CreateMemoryPayload): Promise<MemoryMutationResult> {
  const res = await api.post<MemoryMutationResult>('/memories', payload)
  return res.data
}

export async function updateMemory(id: number, payload: UpdateMemoryPayload): Promise<MemoryMutationResult> {
  const res = await api.put<MemoryMutationResult>(`/memories/${id}`, payload)
  return res.data
}

export async function deleteMemory(id: number): Promise<MemoryMutationResult> {
  const res = await api.delete<MemoryMutationResult>(`/memories/${id}`)
  return res.data
}
