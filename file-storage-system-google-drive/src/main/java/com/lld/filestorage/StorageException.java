package com.lld.filestorage;

/** A refused request, with a message meant for the person using the drive. */
public class StorageException extends RuntimeException {

    public StorageException(String message) {
        super(message);
    }
}
