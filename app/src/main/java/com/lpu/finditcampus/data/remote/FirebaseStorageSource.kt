package com.lpu.finditcampus.data.remote

import android.content.Context
import android.net.Uri
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.domain.model.ItemImage
import kotlinx.coroutines.tasks.await
import java.util.UUID
import com.google.firebase.storage.StorageException
import android.provider.OpenableColumns

open class FirebaseStorageSource(
    private val storage: FirebaseStorage? = runCatching {
        FirebaseStorage.getInstance()
    }.getOrNull()
) {
    private val firebaseStorage: FirebaseStorage
        get() = storage ?: throw IllegalStateException("Firebase Storage unavailable.")

    open suspend fun uploadItemImage(
        context: Context,
        ownerId: String,
        imageUri: Uri
    ): ItemImage = uploadImageToFolder(
        context = context,
        ownerId = ownerId,
        imageUri = imageUri,
        rootFolderPath = Constants.STORAGE_ITEM_IMAGES_PATH
    )

    open suspend fun uploadProfileImage(
        context: Context,
        ownerId: String,
        imageUri: Uri
    ): ItemImage = uploadImageToFolder(
        context = context,
        ownerId = ownerId,
        imageUri = imageUri,
        rootFolderPath = Constants.STORAGE_PROFILE_IMAGES_PATH
    )

    private suspend fun uploadImageToFolder(
        context: Context,
        ownerId: String,
        imageUri: Uri,
        rootFolderPath: String
    ): ItemImage {
        // Validate image file size via ContentResolver
        val contentResolver = context.contentResolver
        val fileDescriptor = contentResolver.openAssetFileDescriptor(imageUri, "r")

        val fileSizeBytes = contentResolver.query(
            imageUri,
            arrayOf(OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                cursor.getLong(0)
            } else {
                null
            }
        } ?: throw IllegalArgumentException(
            "Unable to determine image file size."
        )

        if (fileSizeBytes <= 0L ||
            fileSizeBytes > Constants.MAX_IMAGE_SIZE_BYTES
        ) {
            throw IllegalArgumentException(
                "Image must be greater than 0 bytes and must not exceed 5 MB."
            )
        }
        fileDescriptor?.close()

        val mimeType = context.contentResolver
            .getType(imageUri)
            ?: throw IllegalArgumentException("Unsupported image format")

        if (mimeType !in listOf(
                "image/jpeg",
                "image/png",
                "image/webp"
            )
        ) {
            throw IllegalArgumentException("Only JPEG, PNG and WebP are supported")
        }

        val extension = when (mimeType) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> throw IllegalArgumentException("Unsupported image format")
        }

        val filename = "${UUID.randomUUID()}.$extension"
        val storagePath = "$rootFolderPath/$ownerId/$filename"

        val storageRef = firebaseStorage.reference.child(storagePath)

        val metadata = StorageMetadata.Builder()
            .setContentType(mimeType)
            .setCustomMetadata("ownerId", ownerId)
            .build()

        kotlinx.coroutines.withTimeout(20000L) {
            storageRef.putFile(imageUri, metadata).await()
        }
        val downloadUrl = kotlinx.coroutines.withTimeout(15000L) {
            storageRef.downloadUrl.await().toString()
        }

        return ItemImage(
            url = downloadUrl,
            storagePath = storagePath
        )
    }

    open suspend fun deleteImageByPath(storagePath: String) {
        if (storagePath.isBlank()) return

        try {
            firebaseStorage.reference
                .child(storagePath)
                .delete()
                .await()
        } catch (e: StorageException) {
            // Already deleted is acceptable during retry.
            if (e.errorCode != StorageException.ERROR_OBJECT_NOT_FOUND) {
                throw e
            }
        }
    }

    open suspend fun deleteProfileImages(ownerId: String, exceptStoragePath: String? = null) {
        deleteFolderImages(
            folderPath = "${Constants.STORAGE_PROFILE_IMAGES_PATH}/$ownerId",
            exceptStoragePath = exceptStoragePath
        )
    }

    open suspend fun deleteUserImages(ownerId: String) {
        val folders = listOf(
            "${Constants.STORAGE_ITEM_IMAGES_PATH}/$ownerId",
            "${Constants.STORAGE_PROFILE_IMAGES_PATH}/$ownerId"
        )
        for (folderPath in folders) {
            deleteFolderImages(folderPath = folderPath, exceptStoragePath = null)
        }
    }

    private suspend fun deleteFolderImages(folderPath: String, exceptStoragePath: String?) {
        try {
            val folderRef = firebaseStorage.reference.child(folderPath)
            val result = folderRef.listAll().await()
            for (imageRef in result.items) {
                if (exceptStoragePath != null && imageRef.path.trimStart('/') == exceptStoragePath.trimStart('/')) {
                    continue
                }
                try {
                    imageRef.delete().await()
                } catch (e: StorageException) {
                    if (e.errorCode != StorageException.ERROR_OBJECT_NOT_FOUND) {
                        throw e
                    }
                }
            }
        } catch (e: StorageException) {
            if (e.errorCode != StorageException.ERROR_OBJECT_NOT_FOUND) {
                throw e
            }
        }
    }
}
