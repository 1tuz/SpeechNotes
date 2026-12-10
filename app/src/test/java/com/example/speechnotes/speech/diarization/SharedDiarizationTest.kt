package com.example.speechnotes.speech.diarization

import org.junit.Assert.*
import org.junit.Test

class SharedDiarizationTest {
    private val d = SharedDiarization
    private fun v(i: Int) = FloatArray(192) { if (it == i) 1f else 0f }
    private fun scores(label: Int) = FloatArray(d.FRAMES*7) { if (it%7 == label) 1f else 0f }
    @Test fun powersetAndOverlap() {
        assertArrayEquals(intArrayOf(0,1,2,4,3,5,6),IntArray(7){d.powerset(scores(it))[0]})
        assertEquals(0,d.soloAudio(FloatArray(d.WINDOW),0,d.powerset(scores(4)),0).size)
    }
    @Test fun globalLabels() {
        assertArrayEquals(intArrayOf(1,2,1,3),d.cluster(listOf(SharedDiarization.Observation(0,v(0)),SharedDiarization.Observation(0,v(0)),SharedDiarization.Observation(1,v(0)),SharedDiarization.Observation(2,v(1)))))
    }
    @Test fun silenceAndSingleVoice() {
        assertTrue(d.run(FloatArray(d.WINDOW),object:SharedDiarization.Backend {
            override fun segment(pcm:FloatArray)=scores(0)
            override fun embed(pcm:FloatArray):FloatArray=error("Must not embed silence")
        }).isEmpty())
        val turns=d.run(FloatArray(d.WINDOW*2),object:SharedDiarization.Backend {
            override fun segment(pcm:FloatArray)=scores(1)
            override fun embed(pcm:FloatArray)=v(0)
        })
        assertEquals(listOf(SharedDiarization.Turn(0.0,20.0,1)),turns)
    }
    @Test fun ambiguousWordsArePreserved() {
        val words=listOf(SharedDiarization.Word("Hello",0.0,1.0),SharedDiarization.Word("world",1.0,2.0),SharedDiarization.Word("!",2.0,2.0,true))
        val output=d.assignWords(words,listOf(SharedDiarization.Turn(0.0,2.0,1),SharedDiarization.Turn(1.0,2.0,2)))
        assertEquals(listOf(1,null,null),output.map{it.speakerId})
        assertEquals(words,output.map{it.word})
    }
}
