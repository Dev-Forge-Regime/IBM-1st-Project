package org.myweb.uniplace.domain.inspection.domain.application;

import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.util.CustomMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Base64;
import java.util.HexFormat;

record InspectionPhoto(byte[] bytes, String extension) {
    static final int MAX_BYTES = 10 * 1024 * 1024;

    static InspectionPhoto fromUpload(MultipartFile upload) {
        if (upload.getSize() > MAX_BYTES) {
            throw new BusinessException(ErrorCode.INSPECTION_IMAGE_TOO_LARGE);
        }
        try (var stream = upload.getInputStream()) {
            return fromBytes(stream.readNBytes(MAX_BYTES + 1));
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INSPECTION_INVALID_IMAGE);
        }
    }

    static InspectionPhoto fromBytes(byte[] bytes) {
        if (bytes.length > MAX_BYTES) {
            throw new BusinessException(ErrorCode.INSPECTION_IMAGE_TOO_LARGE);
        }
        String header = HexFormat.of().formatHex(bytes, 0, Math.min(bytes.length, 12));
        if (header.startsWith("89504e470d0a1a0a")) return new InspectionPhoto(bytes, "png");
        if (header.startsWith("ffd8ff")) return new InspectionPhoto(bytes, "jpeg");
        if (header.startsWith("474946383761") || header.startsWith("474946383961")) {
            return new InspectionPhoto(bytes, "gif");
        }
        if (header.length() == 24 && header.startsWith("52494646") && header.endsWith("57454250")) {
            return new InspectionPhoto(bytes, "webp");
        }
        throw new BusinessException(ErrorCode.INSPECTION_INVALID_IMAGE);
    }

    String base64() {
        return Base64.getEncoder().encodeToString(bytes);
    }

    MultipartFile asUpload(String name) {
        return new CustomMultipartFile(bytes, name + "." + extension, "image/" + extension);
    }
}
