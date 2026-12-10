package com.example.speechnotes.speech.diarization

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/** Owns two CPU sessions; use off the main thread and close after the job. */
class OrtDiarizationBackend(segmentationPath: String, embeddingPath: String) : SharedDiarization.Backend, AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val segmentation = session(segmentationPath)
    private val embedding = try { session(embeddingPath) } catch (e: Throwable) { segmentation.close(); throw e }
    private fun session(path: String): OrtSession = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(4)
        options.setInterOpNumThreads(1)
        env.createSession(path,options)
    }
    private fun run(session: OrtSession, pcm: FloatArray, shape: LongArray, expected: LongArray): FloatArray {
        require(session.inputNames.size==1 && session.outputNames.size==1)
        OnnxTensor.createTensor(env,FloatBuffer.wrap(pcm),shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val output=result.get(0) as OnnxTensor
                require(output.info.shape.contentEquals(expected)) { "Unexpected diarization model output shape" }
                val buffer=output.floatBuffer
                return FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
        }
    }
    override fun segment(pcm: FloatArray) = run(segmentation,pcm,longArrayOf(1,1,160000),longArrayOf(1,589,7))
    override fun embed(pcm: FloatArray) = run(embedding,pcm,longArrayOf(1,pcm.size.toLong()),longArrayOf(1,192))
    override fun close() { try { embedding.close() } finally { segmentation.close() } }
}
