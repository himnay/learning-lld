package com.lld.bookstore.digital;

import com.lld.bookstore.model.Isbn;

/**
 * A completed download. The file is watermarked with its owner ("social DRM"): it does not stop copying, but a copy
 * found online says whose it was.
 */
public record Download(Isbn isbn, String deviceId, String watermark) {
}
