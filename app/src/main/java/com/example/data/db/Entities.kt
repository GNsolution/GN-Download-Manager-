package com.example.data.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import androidx.room.TypeConverter

enum class DownloadStatus {
    QUEUED,
    PROBING,
    ACTIVE,
    PAUSED,
    COMPLETED,
    FAILED,
    RECOVERABLE
}

enum class SegmentStatus {
    PENDING,
    ACTIVE,
    PAUSED,
    COMPLETED,
    FAILED
}

enum class MediaOperationType {
    INSPECT,
    EXTRACT_AUDIO,
    MUX_AV
}

enum class MediaJobStatus {
    RUNNING,
    COMPLETED,
    FAILED
}

enum class DownloadTaskMode {
    DIRECT,
    HLS_MERGE,
    SPLIT_MUX
}

@Entity(tableName = "download_tasks")
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val url: String,
    val fileName: String,
    val mimeType: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val segmentCount: Int,
    val supportsRange: Boolean,
    val status: DownloadStatus,
    val localTempPath: String,
    val outputUri: String?,
    val errorMessage: String?,
    val taskMode: DownloadTaskMode = DownloadTaskMode.DIRECT,
    val audioSourceUrl: String? = null,
    val extractAudioAfterDownload: Boolean = false,
    val headersJson: String? = null,
    val sourcePageUrl: String? = null,
    val preferredHeight: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "download_segments",
    foreignKeys = [
        ForeignKey(
            entity = DownloadTaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["taskId"])]
)
data class DownloadSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val taskId: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long,
    val status: SegmentStatus
)

data class DownloadTaskWithSegments(
    @Embedded val task: DownloadTaskEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "taskId"
    )
    val segments: List<DownloadSegmentEntity>
)

@Entity(tableName = "sniffed_media")
data class SniffedMediaEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val pageUrl: String,
    val pageTitle: String,
    val mediaUrl: String,
    val mimeType: String,
    val qualityLabel: String,
    val estimatedBytes: Long,
    val detectedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "media_jobs")
data class MediaJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val operation: MediaOperationType,
    val title: String,
    val primaryInputUri: String,
    val secondaryInputUri: String? = null,
    val outputUri: String? = null,
    val progress: Float = 0f,
    val status: MediaJobStatus = MediaJobStatus.RUNNING,
    val summaryText: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

class GnTypeConverters {
    @TypeConverter
    fun fromDownloadStatus(value: DownloadStatus): String = value.name

    @TypeConverter
    fun toDownloadStatus(value: String): DownloadStatus =
        runCatching { DownloadStatus.valueOf(value) }.getOrDefault(DownloadStatus.PAUSED)

    @TypeConverter
    fun fromSegmentStatus(value: SegmentStatus): String = value.name

    @TypeConverter
    fun toSegmentStatus(value: String): SegmentStatus =
        runCatching { SegmentStatus.valueOf(value) }.getOrDefault(SegmentStatus.PAUSED)

    @TypeConverter
    fun fromMediaOp(value: MediaOperationType): String = value.name

    @TypeConverter
    fun toMediaOp(value: String): MediaOperationType =
        runCatching { MediaOperationType.valueOf(value) }.getOrDefault(MediaOperationType.INSPECT)

    @TypeConverter
    fun fromMediaJobStatus(value: MediaJobStatus): String = value.name

    @TypeConverter
    fun toMediaJobStatus(value: String): MediaJobStatus =
        runCatching { MediaJobStatus.valueOf(value) }.getOrDefault(MediaJobStatus.FAILED)

    @TypeConverter
    fun fromTaskMode(value: DownloadTaskMode): String = value.name

    @TypeConverter
    fun toTaskMode(value: String): DownloadTaskMode =
        runCatching { DownloadTaskMode.valueOf(value) }.getOrDefault(DownloadTaskMode.DIRECT)
}
