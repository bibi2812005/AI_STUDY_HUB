# AI Chatbot (Hỏi đáp dựa trên tài liệu, Tóm tắt nội dung) - Spec kỹ thuật

## 1. Context & Goals
- Mục tiêu: Cung cấp dịch vụ chatbot AI cho phép sinh viên hỏi đáp trực tiếp trên nội dung tài liệu đã lưu, nhận tóm tắt nội dung, trích xuất điểm chính và tham chiếu nguồn gốc (source-aware answers). Hỗ trợ cải thiện hiệu quả học tập và tăng khả năng tìm kiếm thông tin nội dung.
- Ràng buộc: độ trễ phản hồi thấp, chi phí gọi API AI, quyền riêng tư dữ liệu, tuân thủ bản quyền, khả năng scale để phục vụ nhiều concurrent users, index hóa nội dung tài liệu bằng pipeline trích xuất và lưu trữ embeddings hoặc chỉ mục tìm kiếm.

## 2. User Stories
- US-A1: Ask Question
  - As a User, I want hỏi câu hỏi bằng ngôn ngữ tự nhiên dựa trên nội dung tài liệu để nhận câu trả lời chính xác có dẫn nguồn.
- US-A2: Summarize Document
  - As a User, I want nhận tóm tắt ngắn/gợi ý chi tiết của một tài liệu hoặc tập hợp tài liệu.
- US-A3: Contextualize by Document
  - As a User, I want giới hạn phạm vi trả lời chỉ từ các tài liệu được chọn (document-scoped QA).
- US-A4: Conversation History
  - As a User, I want xem lại lịch sử chat và tiếp tục hội thoại để tạo ngữ cảnh liên tục.
- US-A5: Cite Sources
  - As a User, I want câu trả lời kèm tham chiếu đến đoạn văn/xuyên trang (page), kèm link/tên tài liệu.
- US-A6: Feedback & Rating
  - As a User, I want đánh giá chất lượng câu trả lời để cải thiện mô hình/benchmarking.
- US-A7: Admin Controls
  - As an Admin, I want cấu hình model provider, token limits, logging và blacklist tài liệu nhạy cảm.
- US-A8: Privacy & Opt-out
  - As an Owner, I want quyền loại bỏ tài liệu khỏi index AI hoặc chỉ cho phép local-only indexing.
- US-A9: Batch Summarization
  - As a User, I want tạo tóm tắt hàng loạt cho nhiều tài liệu (ví dụ, theo môn học).
- US-A10: Rate Limiting & Quotas
  - As a System, I want giới hạn số câu hỏi/chi phí per-user để kiểm soát chi phí.

## 3. DB Schema (Postgres-style + vector store notes)
- chatbot_sessions
  - id UUID PRIMARY KEY
  - user_id UUID REFERENCES users(id)
  - document_scope JSONB NULL -- list of document ids or subject filters
  - model_config JSONB -- model version, temperature, max_tokens
  - created_at TIMESTAMP, updated_at TIMESTAMP

- chatbot_messages
  - id UUID PRIMARY KEY
  - session_id UUID REFERENCES chatbot_sessions(id)
  - sender TEXT -- user|bot|system
  - message TEXT -- raw user message or bot content
  - response_metadata JSONB -- tokens_used, model, confidence, citations
  - created_at TIMESTAMP

- ai_requests
  - id UUID PRIMARY KEY
  - user_id UUID
  - prompt TEXT
  - model TEXT
  - request_payload JSONB
  - response_payload JSONB
  - cost_estimate NUMERIC
  - created_at TIMESTAMP

- document_index
  - id UUID PRIMARY KEY (doc_chunk_id)
  - document_id UUID REFERENCES documents(id)
  - chunk_index INT
  - text TEXT
  - text_vector VECTOR/bytea (if using PG vector extension) OR external vector_store_id
  - metadata JSONB -- page, offset, length
  - created_at TIMESTAMP
  - Indexes: (document_id), vector index on text_vector OR mapping to external vector DB

- citations
  - id UUID PRIMARY KEY
  - message_id UUID REFERENCES chatbot_messages(id)
  - document_id UUID REFERENCES documents(id)
  - chunk_index INT
  - snippet TEXT
  - score NUMERIC

- ai_config
  - id UUID PRIMARY KEY
  - provider TEXT -- openai, openrouter, local
  - api_endpoint TEXT
  - api_key_ref TEXT -- reference to vault
  - default_model TEXT
  - max_tokens INT
  - rate_limits JSONB
  - is_active BOOLEAN

Notes:
- Vector store can be external (Pinecone, Milvus, Weaviate) or Postgres with vector extension. document_index stores chunked text for retrieval-augmented generation (RAG).
- Keep user PII and content consent flags in documents table or separate privacy table.

## 4. API Contract (REST v1) - Auth: Bearer JWT
Error model: { code, message, details? }

- POST /api/v1/chat/sessions
  - Create a new chat session
  - Request: { documentScope?: [documentId], modelConfig?: { model, temperature } }
  - Response 201: { sessionId, createdAt }

- POST /api/v1/chat/sessions/{sessionId}/messages
  - Send user message and get bot reply (sync or queued)
  - Request: { message: string, topK?: int, retrievalLimit?: int }
  - Response 200: { messageId, reply: { text, citations: [{ documentId, chunkIndex, snippet, score }], metadata: { tokensUsed, model, latency } } }
  - Behavior: perform retrieval from document_index, build RAG prompt, call AI provider, store messages and ai_requests, return reply.

- GET /api/v1/chat/sessions/{sessionId}/messages
  - Response 200: { messages: [chatbot_messages] }

- POST /api/v1/chat/sessions/{sessionId}/summarize
  - Request: { scope: documentId | [documentId] | session, summaryType: short|detailed|bullet, lengthHint?: int }
  - Response 200: { summary: string, citations: [...] }

- POST /api/v1/chat/feedback
  - Request: { messageId, rating: 1-5, comment? }
  - Response 200: { status: "received" }

- GET /api/v1/chat/models
  - List available models and cost estimates
  - Response 200: [{ model, provider, price_per_1k_tokens, latency_estimate }]

- POST /api/v1/chat/admin/reindex
  - Trigger reindexing of documents into vector store (admin)
  - Request: { documentIds? | subjectId? }
  - Response 202: { jobId }

- GET /api/v1/chat/usage
  - Returns usage per user/session for billing/monitoring (admin)

- Webhooks: POST /webhooks/chat/events
  - For async job updates (indexing_complete, model_error)

Security & privacy:
- Enforce document_scope and access checks before indexing or retrieving chunks.
- Mask or redact sensitive info before sending to third-party AI providers unless user consented.
- Support opt-out flag per document.

## 5. Acceptance Criteria (Given / When / Then)
- US-A1 Ask Question (basic)
  - Given: authenticated user with access to document D, session active
  - When: POST message "What is topic X?" to /chat/sessions/{sessionId}/messages
  - Then: system returns 200 with reply text relevant to document D, includes at least one citation to a document chunk (documentId + snippet), stores both user message and bot response, and logs ai_request.

- US-A2 Summarize Document
  - Given: authenticated user and documentId
  - When: POST /chat/sessions/{id}/summarize with summaryType=short
  - Then: return concise summary (<200 words) capturing main points and include citations to document sections; store summary as bot message.

- US-A3 Document-scoped QA
  - Given: session created with documentScope=[D1,D2]
  - When: user asks a question
  - Then: retrieval retrieves chunks only from D1/D2; reply references sources within those documents; do not use external corpus.

- US-A4 Conversation History
  - Given: multiple messages exchanged
  - When: GET /chat/sessions/{sessionId}/messages
  - Then: return ordered list of messages with sender, timestamp and any citations; subsequent messages can use previous messages as context (maintain sliding window limit).

- US-A5 Cite Sources
  - Given: answer generated from RAG
  - When: reply returned
  - Then: include citations array with documentId, chunkIndex, snippet and confidence score; each citation links to document detail endpoint.

- US-A6 Feedback Loop
  - Given: user submits feedback on messageId
  - When: POST /api/v1/chat/feedback
  - Then: feedback persisted and available in admin UI; negative feedback flags message for review; positive feedback increments quality metrics.

- US-A7 Privacy Opt-out
  - Given: owner flags document as "opt-out"
  - When: document flagged
  - Then: document removed from document_index and excluded from future retrievals; existing sessions invalidate citations to it.

- US-A8 Rate Limits & Cost Control
  - Given: per-user token quota
  - When: user exceeds quota
  - Then: API returns 429 with message and suggests upgrade or wait; admin logs cost overrun.

- US-A9 Reindexing
  - Given: admin triggers reindex for a set of documents
  - When: POST /chat/admin/reindex
  - Then: job enqueued; status available via webhook or GET job status; once complete, documents searchable in RAG pipeline.

## 6. Non-functional & Operational Notes
- Retrieval strategy: chunk documents (2-5 paragraph or ~500 tokens), generate embeddings, perform ANN search (topK) then re-rank with BM25 or hybrid method.
- Embeddings & models: separate embedding model from generative model to optimize cost; cache embeddings per chunk and update only on document change.
- Context window & prompt engineering: maintain sliding window of recent messages + retrieved chunks; truncate/condense long history via summarization.
- Latency & SLA: aim P95 response < 2s for retrieval-only operations and < 2-5s for complete RAG+generation depending on model; implement async fallback if model slow.
- Cost tracking: estimate token usage per request; expose per-user cost dashboard; implement soft/hard limits.
- Security: encrypt embeddings at rest if required; do not log full user prompt to third-party providers unless consented; use a secrets manager for API keys.
- Monitoring & Observability: track request latency, token consumption, model errors, citation accuracy, and user feedback scores.
- Explainability: store citations and source snippets for auditability and allow admin review of generated answers.

## 7. Deliverables & Next Steps
- Implement indexing pipeline: extractor -> chunker -> embedding -> vector store.
- Build chat microservice with endpoints above and integrate with chosen AI provider.
- Create admin UI for model/config management, reindexing, and analytics.
- Define retention & privacy policy for prompts, responses, and embeddings.

---

