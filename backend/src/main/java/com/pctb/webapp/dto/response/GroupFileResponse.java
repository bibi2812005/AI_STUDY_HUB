package com.pctb.webapp.dto.response;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.FieldDefaults;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
public class GroupFileResponse {
    String fileId;

    String fileName;

    String mimeType;

    Long fileSize;

    String storageUrl;

    String previewUrl;

    String previewMode;

    Boolean previewSupported;

    String uploadedBy;

    String uploadedAt;

    Boolean deleted;

    String deletedAt;
}
