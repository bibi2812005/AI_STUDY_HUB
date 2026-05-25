# Document Management - Technical Specification

## 1. Context & Goals
- Mục tiêu: Tập trung hoá tài liệu học tập cho sinh viên, lưu trữ trên cloud, hỗ trợ tìm kiếm, preview, chia sẻ và tích hợp AI chatbot để hỏi đáp nội dung.
- Ràng buộc chính: lưu trữ trên cloud; xác thực; hỗ trợ nhiều định dạng; giới hạn kích thước; phụ thuộc dịch vụ AI.

## 2. User Stories
- US-1: Upload tài liệu
  - As a User, I want upload file để lưu trữ và chia sẻ.
- US-1b: Upload lớn (chunked/resumable)
  - As a User, I want upload lớn có resume.
- US-2: List & Browse
  - As a User, I want xem danh sách tài liệu với phân trang và lọc theo môn.
- US-3: Search
  - As a User, I want tìm kiếm toàn văn và theo metadata.
- US-4: View/Preview
  - As a User, I want preview (PDF/image/text) trước khi download.
- US-5: Download
  - As a User, I want tải file gốc.
- US-6: Edit metadata
  - As Owner/Admin, I want chỉnh sửa tiêu đề, mô tả, môn học, tags.
- US-7: Delete / Soft-delete & Restore
  - As Owner/Admin, I want xóa (soft) và phục hồi.
- US-8: Versioning
  - As a User, I want lưu lịch sử version khi upload file mới cho cùng document.
- US-9: Share / Permission
  - As Owner, I want chia sẻ với user/group/công khai với permission.
- US-10: Upload status & resume
  - As a User, I want biết trạng thái upload và resume cho file lớn.
- US-11: Integrate with Chatbot
  - As a User, I want nội dung document được index để chatbot trả lời câu hỏi.

## 3. DB Schema (Postgres-style)
- users
  - id UUID PRIMARY KEY
  - email TEXT UNIQUE
  - name TEXT
  - password_hash TEXT
  - role TEXT (guest/user/admin)
  - created_at TIMESTAMP, updated_at TIMESTAMP

- subjects
  - id UUID PRIMARY KEY
  - name TEXT
  - code TEXT

- documents
  - id UUID PRIMARY KEY
  - owner_id UUID REFERENCES users(id)
  - title TEXT
  - description TEXT
  - subject_id UUID REFERENCES subjects(id)
  - tags JSONB
  - current_version_id UUID
  - size BIGINT
  - mime_type TEXT
  - is_deleted BOOLEAN DEFAULT false
  - created_at TIMESTAMP, updated_at TIMESTAMP
  - Indexes: owner_id, subject_id, GIN(tags)

- document_versions
  - id UUID PRIMARY KEY
  - document_id UUID REFERENCES documents(id)
  - version_number INT
  - storage_path TEXT -- cloud object key or URL
  - file_name TEXT
  - size BIGINT
  - mime_type TEXT
  - uploaded_by UUID REFERENCES users(id)
  - uploaded_at TIMESTAMP
  - checksum TEXT
  - Indexes: document_id, (document_id, version_number)

- uploads
  - id UUID PRIMARY KEY
  - document_id UUID NULL
  - upload_id TEXT UNIQUE
  - status TEXT (pending, uploading, completed, failed)
  - progress INT
  - presigned_url TEXT
  - created_at TIMESTAMP, updated_at TIMESTAMP

- shares
  - id UUID PRIMARY KEY
  - document_id UUID REFERENCES documents(id)
  - target_user_id UUID NULL
  - target_group_id UUID NULL
  - permission TEXT (read, write)
  - token TEXT NULL
  - expires_at TIMESTAMP NULL
  - created_by UUID, created_at TIMESTAMP

- search_index (either tsvector column or external index)
  - document_id UUID
  - content_tsv tsvector
  - metadata JSONB

- audit_logs
  - id UUID PRIMARY KEY
  - actor_id UUID
  - action TEXT
  - target_type TEXT
  - target_id UUID
  - payload JSONB
  - created_at TIMESTAMP

Notes: storage_path points to cloud provider (S3/GCS). Use server-side encryption and lifecycle rules.

## 4. API Contract (REST, v1)
Auth: Bearer JWT. Error model: { code, message, details? }

- POST /api/v1/uploads/initiate
  - Request: { fileName, size, mimeType, metadata }
  - Response 201: { uploadId, presignedUrl, expiresAt, documentDraftId }
  - Errors: 400, 413, 401

- PUT /api/v1/uploads/{uploadId}/complete
  - Request: { checksum, versionMetadata }
  - Response 200: { documentId, versionId, status: "completed" }

- POST /api/v1/documents
  - multipart/form-data: file, title, description, subjectId, tags[]
  - Response 201: { document, version }

- GET /api/v1/documents
  - Query: q, subject, tags, owner, sort, page, pageSize
  - Response 200: { items: [documentSummary], total, page, pageSize }

- GET /api/v1/documents/{id}
  - Response 200: { document detail including versions, shares }

- GET /api/v1/documents/{id}/download
  - Response 302 redirect to presigned URL or 200 { url }

- GET /api/v1/documents/{id}/preview
  - Response 200: { previewUrl, mimeType, expiresAt }

- PATCH /api/v1/documents/{id}
  - Body: { title?, description?, subjectId?, tags? }
  - Response 200: updated document

- DELETE /api/v1/documents/{id}
  - Soft-delete: set is_deleted=true; Response 204

- POST /api/v1/documents/{id}/restore
  - Restore soft-deleted doc; Response 200

- POST /api/v1/documents/{id}/share
  - Body: { targetUserId | groupId | public: bool, permission, expiresAt }
  - Response 201: share record or share token

- GET /api/v1/documents/{id}/versions
  - Response 200: list of versions

- POST /api/v1/documents/{id}/versions/{versionId}/revert
  - Create new version using selected version's file

- GET /api/v1/search
  - Full-text, faceted filters, highlights, pagination

HTTP statuses: 200/201/204/400/401/403/404/413/500.

## 5. Acceptance Criteria (Given / When / Then)
- US-1 Upload (simple)
  - Given: authenticated user on POST /api/v1/documents with valid file <= max_size
  - When: user submits multipart request
  - Then: return 201; documents + document_versions created (version_number=1); file stored in cloud; response includes documentId and version metadata; GET /api/v1/documents/{id} returns it.

- US-1b Upload (large, chunked)
  - Given: authenticated user calls /uploads/initiate with size > threshold
  - When: user uploads chunks and calls /uploads/{id}/complete
  - Then: file assembled; version created; upload.status=completed; return documentId/versionId.

- US-2 List & Filter
  - Given: authenticated user requests GET /api/v1/documents?page=1&pageSize=20&subject=CS101
  - When: server has matching documents
  - Then: return 200 with items[], total; items include id, title, owner, lastModified, snippet; respects pagination and filters.

- US-3 Search
  - Given: indexed documents containing keyword
  - When: user GET /api/v1/documents?q=keyword
  - Then: results ordered by relevance; highlights present; response within SLA.

- US-4 Preview
  - Given: document supports preview
  - When: user GET /api/v1/documents/{id}/preview
  - Then: return previewUrl or stream showing first pages; respects permissions and expiry.

- US-5 Download
  - Given: user has read access
  - When: user GET /api/v1/documents/{id}/download
  - Then: respond with presigned URL valid short-term for original file.

- US-6 Edit metadata
  - Given: owner requests PATCH /api/v1/documents/{id}
  - When: request valid
  - Then: metadata updated; updated_at changed; audit_logs entry created; response 200.

- US-7 Delete & Restore
  - Given: owner calls DELETE /api/v1/documents/{id}
  - When: request valid
  - Then: set is_deleted=true; document hidden from default lists; admin can restore via /restore.

- US-8 Versioning
  - Given: user uploads new file for same document
  - When: upload completes
  - Then: document_versions incremented; current_version_id updated; previous versions retained; can revert.

- US-9 Share
  - Given: owner posts share with read permission
  - When: share created
  - Then: target user can access per permission; public token works if created; expiry enforced.

- US-10 Upload resume
  - Given: interrupted chunked upload
  - When: user resumes with same uploadId
  - Then: upload completes and progress is reported; partial uploads cleaned after TTL.

## 6. Non-functional & Operational Notes
- Auth: JWT + RBAC (guest/user/admin). Public share tokens handled separately.
- Storage: S3/GCS with encryption at rest, lifecycle, CDN for previews.
- Search: Postgres tsvector or ElasticSearch for scale; extractor service for PDF/DOCX->text.
- Preview: worker to generate thumbnails/PDF pages; cache on CDN.
- Quotas & Limits: per-user storage quota, per-file max size, rate limits.
- Security: virus-scanning, content-type verification, signed presigned URLs, audit logs, RBAC checks.
- Monitoring: metrics for upload failures, storage usage, search latency, indexing pipeline.

## 7. Deliverables & Next Steps
- OpenAPI spec (YAML/JSON) generation for endpoints.
- SQL DDL migrations for DB schema.
- Implement minimal endpoints: initiate upload, complete upload, simple upload, list, get, download, preview, patch, delete, share.
- Implement extractor & indexer for chatbot integration.

---

If muốn, có thể xuất thành: Markdown (hiện tại), OpenAPI YAML, hoặc OpenAPI JSON. Hướng tiếp theo: tạo file OpenAPI hoặc migration SQL?"