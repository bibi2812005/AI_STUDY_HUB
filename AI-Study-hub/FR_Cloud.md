# Cloud Storage (Upload/Download & Cloud Integration) - Spec kỹ thuật

## 1. Context & Goals
- Mục tiêu: Cung cấp cơ chế lưu trữ file an toàn, tin cậy và có thể mở rộng trên cloud cho tài liệu học tập; hỗ trợ upload đơn giản và upload lớn (chunked/resumable), download an toàn thông qua presigned URL, quản lý lifecycle, mã hoá và tích hợp với nhiều nhà cung cấp cloud (S3/GCS/Azure Blob).
- Ràng buộc: hạn mức kích thước file, hạn ngạch người dùng, chi phí lưu trữ và băng thông, yêu cầu bảo mật (encryption, virus scan), tích hợp API của nhà cung cấp, tuân thủ quy định (GDPR nếu áp dụng).

## 2. User Stories
- US-C1: Initiate Upload
  - As a User, I want tạo một phiên upload (uploadId) để nhận presigned URL hoặc thông tin chunked, giúp upload file lớn hoặc nhỏ.
- US-C2: Upload Chunked / Resumable
  - As a User, I want upload theo chunk và resume khi bị gián đoạn.
- US-C3: Simple Multipart Upload
  - As a User, I want upload file nhỏ qua multipart/form-data để nhanh chóng tạo document.
- US-C4: Checksum & Integrity
  - As a System, I want verify checksum để đảm bảo file không hỏng khi lưu.
- US-C5: Complete Upload
  - As a User/System, I want hoàn tất upload để file được ghi nhận trong DB và sẵn sàng download/preview.
- US-C6: Generate Download URL
  - As an Authorized User, I want presigned download URL để tải file gốc an toàn (short-lived).
- US-C7: Provider Abstraction & Failover
  - As an Operator, I want cấu hình nhiều provider và khả năng failover hoặc migration.
- US-C8: Storage Policies & Lifecycle
  - As an Admin, I want cấu hình lifecycle (archive, delete), storage-class và retention.
- US-C9: Quota & Billing Enforcement
  - As a System, I want giới hạn quota per-user và báo cáo chi phí lưu trữ.
- US-C10: Virus/Content Scan
  - As a System, I want file được scan trước khi public để đảm bảo an toàn.
- US-C11: Event/Webhook
  - As an Integrator, I want nhận event (upload completed, lifecycle) từ hệ thống để trigger indexer hoặc AI pipeline.

## 3. DB Schema (Postgres-style)
- storage_providers
  - id UUID PRIMARY KEY
  - name TEXT -- e.g., aws-s3, google-gcs
  - type TEXT -- s3/gcs/azure
  - config JSONB -- credentials endpoint, bucket, region, storage_class defaults
  - is_active BOOLEAN
  - created_at TIMESTAMP, updated_at TIMESTAMP

- storage_objects
  - id UUID PRIMARY KEY
  - document_version_id UUID REFERENCES document_versions(id) -- liên kết tới bản file
  - provider_id UUID REFERENCES storage_providers(id)
  - bucket TEXT
  - object_key TEXT -- provider object key
  - storage_class TEXT
  - size BIGINT
  - mime_type TEXT
  - checksum TEXT
  - encrypted BOOLEAN DEFAULT true
  - encryption_alg TEXT NULL
  - lifecycle_state TEXT -- active/archived/deleted
  - created_at TIMESTAMP, updated_at TIMESTAMP
  - Indexes: provider_id, (bucket, object_key)

- uploads (chi tiết session upload)
  - id UUID PRIMARY KEY
  - upload_id TEXT UNIQUE
  - user_id UUID REFERENCES users(id)
  - document_id UUID NULL REFERENCES documents(id)
  - provider_id UUID REFERENCES storage_providers(id)
  - status TEXT (pending, uploading, assembling, completed, failed)
  - total_size BIGINT
  - bytes_received BIGINT
  - parts JSONB -- list of uploaded parts metadata
  - presigned_meta JSONB -- presigned URLs, expires_at
  - created_at TIMESTAMP, updated_at TIMESTAMP

- storage_audit
  - id UUID PRIMARY KEY
  - actor_id UUID
  - action TEXT -- upload_initiated, part_uploaded, upload_completed, object_deleted, lifecycle_changed
  - target_id UUID -- storage_objects.id
  - payload JSONB
  - created_at TIMESTAMP

Notes: storage_objects points to cloud object; document_versions.reference current_version -> storage_objects.id for retrieval. Use server-side encryption config and provider KMS references in config JSONB.

## 4. API Contract (REST v1) - Auth: Bearer JWT
Error model: { code, message, details? }

- POST /api/v1/cloud/uploads/initiate
  - Request JSON: { fileName, size, mimeType, documentId?, providerPreference? }
  - Response 201: { uploadId, providerId, partsStrategy: "single"|"multipart", presigned: { url | parts: [{ partNumber, url }] }, expiresAt }
  - Errors: 400 (invalid), 413 (too_large), 429 (quota), 401

- POST /api/v1/cloud/uploads/{uploadId}/part (or use presigned PUT directly to provider)
  - Purpose: Accept part metadata when using server-assisted upload (optional)
  - Request: { partNumber, etag, size }
  - Response 200: { status: "received" }

- PUT /api/v1/cloud/uploads/{uploadId}/complete
  - Request JSON: { parts: [{ partNumber, etag }], checksum? }
  - Response 200: { status: "completed", storageObjectId, documentVersionId }
  - Side effects: create storage_objects row, link to document_version, enqueue virus-scan & indexing jobs

- POST /api/v1/cloud/uploads/{uploadId}/abort
  - Cancels upload and cleans temporary parts
  - Response 204

- GET /api/v1/cloud/objects/{storageObjectId}
  - Response 200: { id, bucket, objectKey, size, mimeType, checksum, storageClass, providerId, lifecycleState }

- GET /api/v1/cloud/objects/{storageObjectId}/download
  - Generates presigned download URL
  - Query: ?disposition=attachment|inline
  - Response 200: { url, expiresAt }

- GET /api/v1/cloud/providers
  - List configured providers (admin)
  - Response 200: [{ id, name, type, is_active, config_summary }]

- POST /api/v1/cloud/providers/{providerId}/test-credentials
  - Request: none
  - Response 200: { status: "ok", details }

- POST /api/v1/cloud/objects/{storageObjectId}/lifecycle
  - Request: { action: archive|restore|delete, params? }
  - Response 202: accepted; triggers async operations

- GET /api/v1/cloud/uploads/{uploadId}/status
  - Response 200: { uploadId, status, bytesReceived, totalSize, presigned_meta }

- Webhook: POST /webhooks/cloud/events
  - Purpose: provider or internal events for lifecycle, objectRemoved
  - Payload: { eventType, object: { bucket, key }, providerId, timestamp }

Security & permissions: validate user read/write rights for document before issuing presigned URLs; enforce quota and rate limits.

## 5. Acceptance Criteria (Given / When / Then)
- US-C1 Initiate Upload (single)
  - Given: authenticated user requests initiate with fileName and size <= max
  - When: POST /api/v1/cloud/uploads/initiate
  - Then: return 201 with uploadId and presignedUrl (single) and expiresAt; upload.status = pending; storage provider chosen; no file in storage yet.

- US-C2 Initiate Upload (multipart)
  - Given: file size > multipart_threshold
  - When: POST /api/v1/cloud/uploads/initiate
  - Then: return 201 with parts strategy and presigned URLs for each part; client can upload parts directly to provider; upload record created.

- US-C3 Upload Part & Complete
  - Given: client uploads parts to presigned URLs
  - When: client calls PUT /api/v1/cloud/uploads/{uploadId}/complete with parts list
  - Then: server verifies parts (etags), assembles object via provider API, computes checksum, creates storage_objects and document_version, returns completed status; enqueue virus-scan and index job; storage_object.lifecycle_state = active.

- US-C4 Download URL Generation
  - Given: user has read access to document
  - When: GET /api/v1/cloud/objects/{storageObjectId}/download
  - Then: respond 200 with presigned URL valid short-term (e.g., 5 minutes) and correct disposition; URL grants access only to the file and expires.

- US-C5 Integrity & Checksum
  - Given: upload completed
  - When: server assembles and verifies checksum
  - Then: if checksum mismatch, mark upload failed and return 400 with details; do not create document_version; parts cleaned up.

- US-C6 Quota Enforcement
  - Given: user near quota
  - When: initiate upload exceeding quota
  - Then: return 429 or 403 with message; prevent upload initiation.

- US-C7 Virus Scan Blocking
  - Given: upload completed and scan not yet finished
  - When: client requests download immediately
  - Then: if scan pending, deny public access or return notice; after scan passing, allow download; if infected, mark object quarantined and notify owner.

- US-C8 Provider Failover
  - Given: primary provider API failing
  - When: server attempts to create object
  - Then: try failover provider if configured; if all fail, return 503 and mark upload failed; log incident.

- US-C9 Lifecycle Actions
  - Given: admin triggers archive action
  - When: POST /api/v1/cloud/objects/{id}/lifecycle
  - Then: object moved to archive storage class or flagged archived; preview/download behavior adjusted; event emitted.

- US-C10 Webhooks & Indexing
  - Given: upload completed
  - When: upload completes and object stored
  - Then: webhook/internal event enqueued with storageObjectId; indexer service consumes event to extract text and index for search/AI.

## 6. Operational Notes
- Use presigned URLs for scale: clients upload directly to provider to avoid server bandwidth bottleneck.
- Choose multipart threshold (e.g., 50MB) to decide between single PUT and multipart.
- Implement retries/backoff and idempotency for parts and complete calls.
- Store minimal sensitive credentials in secure vault; provider config contains KMS key references for SSE.
- Retain parts and temporary uploads for a TTL (e.g., 24h) then cleanup.
- Monitor: upload failure rate, assembly time, storage cost per user, percent of infected files.
- Audit logs for every upload/download/lifecycle action.

---

(Tập trung trình bày dưới dạng Markdown như yêu cầu.)