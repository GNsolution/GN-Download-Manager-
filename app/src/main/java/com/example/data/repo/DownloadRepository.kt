package com.example.data.repo

import com.example.data.db.DownloadDao
import com.example.data.db.DownloadSegmentEntity
import com.example.data.db.DownloadStatus
import com.example.data.db.DownloadTaskEntity
import com.example.data.db.DownloadTaskWithSegments
import com.example.data.db.MediaJobDao
import com.example.data.db.MediaJobEntity
import com.example.data.db.MediaJobStatus
import com.example.data.db.SegmentStatus
import com.example.data.db.SniffedMediaDao
import com.example.data.db.SniffedMediaEntity
import kotlinx.coroutines.flow.Flow

class DownloadRepository(
    private val downloadDao: DownloadDao,
    private val sniffedMediaDao: SniffedMediaDao,
    private val mediaJobDao: MediaJobDao
) {
    val allTasks: Flow<List<DownloadTaskWithSegments>> = downloadDao.observeAllTasksWithSegments()
    val recentSniffedMedia: Flow<List<SniffedMediaEntity>> = sniffedMediaDao.observeRecentSniffedMedia()
    val mediaJobs: Flow<List<MediaJobEntity>> = mediaJobDao.observeJobs()

    suspend fun reconcileInterruptedTasks(): Int {
        downloadDao.pauseActiveSegmentsOnRecovery()
        return downloadDao.markInterruptedAsRecoverable()
    }

    suspend fun getTaskWithSegments(taskId: Long): DownloadTaskWithSegments? =
        downloadDao.getTaskWithSegments(taskId)

    suspend fun createTask(task: DownloadTaskEntity, segments: List<DownloadSegmentEntity>): Long {
        val id = downloadDao.insertTask(task)
        if (segments.isNotEmpty()) {
            downloadDao.insertSegments(segments.map { it.copy(taskId = id) })
        }
        return id
    }

    suspend fun updateTask(task: DownloadTaskEntity) = downloadDao.updateTask(task)

    suspend fun replaceSegments(taskId: Long, segments: List<DownloadSegmentEntity>) {
        downloadDao.deleteSegmentsForTask(taskId)
        downloadDao.insertSegments(segments.map { it.copy(taskId = taskId) })
    }

    suspend fun updateSegmentProgress(segmentId: Long, downloadedBytes: Long, status: SegmentStatus) {
        downloadDao.updateSegmentProgress(segmentId, downloadedBytes, status)
    }

    suspend fun updateTaskProgress(taskId: Long, downloadedBytes: Long, speedBytesPerSec: Long) {
        downloadDao.updateTaskProgress(taskId, downloadedBytes, speedBytesPerSec, System.currentTimeMillis())
    }

    suspend fun updateTaskStatus(taskId: Long, status: DownloadStatus, errorMessage: String? = null) {
        downloadDao.updateTaskStatus(taskId, status, errorMessage, System.currentTimeMillis())
    }

    suspend fun markTaskCompleted(taskId: Long, totalBytes: Long, outputUri: String) {
        downloadDao.markTaskCompleted(taskId, totalBytes, outputUri, System.currentTimeMillis())
    }

    suspend fun deleteTask(taskId: Long) = downloadDao.deleteTaskById(taskId)

    suspend fun clearCompletedTasks() = downloadDao.clearCompletedTasks()

    suspend fun addSniffedMedia(entity: SniffedMediaEntity) = sniffedMediaDao.insert(entity)

    suspend fun clearSniffedMediaHistory() = sniffedMediaDao.clearAll()

    suspend fun createMediaJob(job: MediaJobEntity): Long = mediaJobDao.insert(job)

    suspend fun updateMediaJobProgress(jobId: Long, progress: Float) =
        mediaJobDao.updateProgress(jobId, progress)

    suspend fun finishMediaJob(
        jobId: Long,
        status: MediaJobStatus,
        progress: Float,
        outputUri: String?,
        summaryText: String
    ) = mediaJobDao.finishJob(jobId, status, progress, outputUri, summaryText)

    suspend fun deleteMediaJob(jobId: Long) = mediaJobDao.deleteJob(jobId)
}
