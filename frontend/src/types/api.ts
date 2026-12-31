export type ThemeMode = 'dark' | 'light'
export type WorkspaceTab = 'chat' | 'knowledge'

export interface AuthUser {
  id: string
  username: string
  displayName?: string | null
  createdAt?: string
}

export interface AuthResponse {
  token: string
  user: AuthUser
}

export interface KbSpace {
  id: string
  name: string
  description?: string | null
  embeddingModel: string
  embeddingDim: number
  createdAt?: string
  updatedAt?: string
}

export interface KbDocument {
  id: string
  kbId: string
  fileName: string
  fileExt: string
  fileSize: number
  fileMd5?: string
  parseStatus: number // 0=pending, 1=parsing, 2=completed, 3=failed
  retryCount: number
  errorMsg?: string | null
  chunkCount: number
  taskUpdatedAt?: string
  createdAt?: string
  updatedAt?: string
}

export interface UploadView {
  document: KbDocument
  deduped: boolean
  action: 'created' | 'existing_completed' | 'in_progress' | 'failed_requires_retry' | 'retried' | 'reparse_queued' | string
  message: string
}

export interface ChunkDetailView {
  id: string
  docId: string
  kbId: string
  docName: string
  chunkType: number
  headingPath: string[]
  content: string
  tokenCount: number
}

export interface ChunkSummaryView {
  id: string
  parentChunkId?: string | null
  chunkType: number
  chunkIndex: number
  headingPath: string[]
  content: string
  tokenCount: number
}

export interface DocumentChunksView {
  docId: string
  kbId: string
  fileName: string
  parseStatus: number
  parentCount: number
  childCount: number
  totalTokens: number
  chunks: ChunkSummaryView[]
}

export interface Citation {
  index: number
  docId?: string
  kbId?: string
  docName: string
  chunkId?: string
  parentChunkId?: string | null
  excerpt: string
  headingPath?: string[]
  parentTokenCount?: number
  vecScore?: number | null
  kwScore?: number | null
  rrfScore?: number | null
  rerankScore?: number | null
  sourceDeleted?: boolean
}

export interface ChatSession {
  id: string
  title: string
  kbIds: string[]
  summary?: string | null
  createdAt?: string
  updatedAt?: string
}

export type MessageStatus = 'generating' | 'success' | 'cancelled' | 'failed'

export interface ChatMessage {
  id: string
  sessionId?: string
  role: 'user' | 'assistant'
  content: string
  status: MessageStatus | string
  citations?: Citation[]
  keywords?: string[]
  rewrittenQuery?: string
  effectiveMode?: string
  model?: string
  promptTokens?: number | null
  completionTokens?: number | null
  totalTokens?: number | null
  firstTokenMs?: number | null
  totalMs?: number | null
  errorMsg?: string | null
  createdAt?: string
  updatedAt?: string
}

export interface CitationsEventPayload {
  messageId: string
  citations?: Citation[]
  refused?: boolean
  refusalReason?: string
  rewrittenQuery?: string
  keywords?: string[]
  requestedMode?: string
  effectiveMode?: string
  evidenceMode?: string
  retrievalMs?: number
}

export interface DeltaEventPayload {
  messageId: string
  delta?: string
}

export interface DoneEventPayload {
  messageId: string
  status?: MessageStatus
  promptTokens?: number | null
  completionTokens?: number | null
  totalTokens?: number | null
  firstTokenMs?: number | null
  totalMs?: number | null
  refused?: boolean
}

export interface ErrorEventPayload {
  messageId?: string
  status?: string
  message?: string
}
