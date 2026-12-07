package com.pawnai.assistant.recorder

import aws.sdk.kotlin.runtime.auth.credentials.StaticCredentialsProvider
import aws.sdk.kotlin.services.s3.S3Client
import aws.sdk.kotlin.services.s3.model.HeadBucketRequest
import aws.sdk.kotlin.services.s3.model.PutObjectRequest
import aws.smithy.kotlin.runtime.client.config.RequestHttpChecksumConfig
import aws.smithy.kotlin.runtime.client.config.ResponseHttpChecksumConfig
import aws.smithy.kotlin.runtime.content.asByteStream
import aws.smithy.kotlin.runtime.net.url.Url
import java.io.File

/** Stores a chunk file under an object key. */
interface ChunkUploader : AutoCloseable {
    val bucket: String
    suspend fun upload(file: File, key: String)
    override fun close() {}
}

/** S3 / MinIO upload (pawnai-recorder's `S3AudioUploader`). */
class S3ChunkUploader(private val config: RecorderConfig) : ChunkUploader {
    override val bucket = config.bucket
    private val client = S3Client {
        region = config.region.ifBlank { "us-east-1" }
        endpointUrl = Url.parse(config.endpointUrl())
        forcePathStyle = config.pathStyle
        requestChecksumCalculation = RequestHttpChecksumConfig.WHEN_REQUIRED
        responseChecksumValidation = ResponseHttpChecksumConfig.WHEN_REQUIRED
        credentialsProvider = StaticCredentialsProvider {
            accessKeyId = config.accessKey
            secretAccessKey = config.secretKey
        }
    }

    override suspend fun upload(file: File, key: String) {
        client.putObject(
            PutObjectRequest {
                bucket = this@S3ChunkUploader.bucket
                this.key = key
                body = file.asByteStream()
                contentType = when (file.extension.lowercase()) { "flac" -> "audio/flac"; "wav" -> "audio/wav"; else -> "application/octet-stream" }
            },
        )
    }

    /** For the settings page: can we reach the bucket with these keys? */
    suspend fun check(): Result<Unit> = runCatching { client.headBucket(HeadBucketRequest { bucket = this@S3ChunkUploader.bucket }); Unit }

    override fun close() {
        runCatching { client.close() }
    }
}
