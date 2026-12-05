package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {

    @Transaction
    @Query("SELECT * FROM download_tasks ORDER BY createdAt DESC")
    fun observeAllTasksWithSegments(): Flow<List<DownloadTaskWithSegments>>

    @Transaction
    @Query("SELECT * FROM download_tasks WHERE id = :taskId")
    suspend fun getTaskWithSegments(taskId: Long): DownloadTaskWithSegments?

    @Query("SELECT * FROM download_tasks WHERE status IN ('ACTIVE', 'QUEUED', 'PROBING')")
    suspend fun getRunningOrQueuedTasks(): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: DownloadTaskEntity): Long

    @Update
    suspend fun updateTask(task: DownloadTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegments(segments: List<DownloadSegmentEntity>)

    @Query("DELETE FROM download_segments WHERE taskId = :taskId")
    suspend fun deleteSegmentsForTask(taskId: Long)

    @Query("UPDATE download_segments SET downloadedBytes = :downloadedBytes, status = :status WHERE id = :segmentId")
    suspend fun updateSegmentProgress(segmentId: Long, downloadedBytes: Long, status: SegmentStatus)

    @Query(
        "UPDATE download_tasks SET downloadedBytes = :downloadedBytes, speedBytesPerSec = :speed, updatedAt = :updatedAt WHERE id = :taskId"
    )
    suspend fun updateTaskProgress(taskId: Long, downloadedBytes: Long, speed: Long, updatedAt: Long)

    @Query(
        "UPDATE download_tasks SET status = :status, speedBytesPerSec = 0, errorMessage = :errorMessage, updatedAt = :updatedAt WHERE id = :taskId"
    )
    suspend fun updateTaskStatus(
        taskId: Long,
        status: DownloadStatus,
        errorMessage: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET status = 'COMPLETED', downloadedBytes = :totalBytes, totalBytes = :totalBytes, speedBytesPerSec = 0, outputUri = :outputUri, errorMessage = NULL, updatedAt = :updatedAt WHERE id = :taskId"
    )
    suspend fun markTaskCompleted(
        taskId: Long,
        totalBytes: Long,
        outputUri: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET status = 'RECOVERABLE', speedBytesPerSec = 0, updatedAt = :now WHERE status IN ('ACTIVE', 'PROBING', 'QUEUED')"
    )
    suspend fun markInterruptedAsRecoverable(now: Long = System.currentTimeMillis()): Int

    @Query(
        "UPDATE download_segments SET status = 'PAUSED' WHERE status = 'ACTIVE'"
    )
    suspend fun pauseActiveSegmentsOnRecovery()

    @Query("DELETE FROM download_tasks WHERE id = :taskId")
    suspend fun deleteTaskById(taskId: Long)

    @Query("DELETE FROM download_tasks WHERE status = 'COMPLETED'")
    suspend fun clearCompletedTasks()
}

@Dao
interface SniffedMediaDao {
    @Query("SELECT * FROM sniffed_media ORDER BY detectedAt DESC LIMIT 100")
    fun observeRecentSniffedMedia(): Flow<List<SniffedMediaEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: SniffedMediaEntity): Long

    @Query("DELETE FROM sniffed_media")
    suspend fun clearAll()
}

@Dao
interface MediaJobDao {
    @Query("SELECT * FROM media_jobs ORDER BY createdAt DESC LIMIT 50")
    fun observeJobs(): Flow<List<MediaJobEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(job: MediaJobEntity): Long

    @Query("UPDATE media_jobs SET progress = :progress WHERE id = :jobId")
    suspend fun updateProgress(jobId: Long, progress: Float)

    @Query(
        "UPDATE media_jobs SET status = :status, progress = :progress, outputUri = :outputUri, summaryText = :summaryText WHERE id = :jobId"
    )
    suspend fun finishJob(
        jobId: Long,
        status: MediaJobStatus,
        progress: Float,
        outputUri: String?,
        summaryText: String
    )

    @Query("DELETE FROM media_jobs WHERE id = :jobId")
    suspend fun deleteJob(jobId: Long)
}
