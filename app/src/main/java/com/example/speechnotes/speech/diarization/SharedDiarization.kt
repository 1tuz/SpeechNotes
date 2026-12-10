package com.example.speechnotes.speech.diarization

import kotlin.math.*

/** Platform-neutral reference implementation matching web/src/diarization/core.ts. */
object SharedDiarization {
    const val RATE = 16000
    const val WINDOW = 160000
    const val HOP = 40000
    const val FRAME = 270
    const val CENTER = 495
    const val FRAMES = 589
    // Общий с web/src/diarization/models.ts комплект: FP32-сегментация из whiscribe
    // (INT8 не работает на Android ORT 1.22.0 — ORT_NOT_IMPLEMENTED ConvInteger).
    const val SEGMENTATION_SHA = "220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079"
    const val EMBEDDING_SHA = "4778b1e84c49d7e3dc0ee5caf6aef69a357f42a8f73d38b42cb39bf39024e452"
    const val SEGMENTATION_URL = "https://huggingface.co/s1lvrn0/whiscribe-diarization/resolve/ed1139a/pyannote-segmentation-3.0.onnx"
    const val EMBEDDING_URL = "https://huggingface.co/s1lvrn0/whiscribe-diarization/resolve/ed1139a/redimnet2-b3-vox2-lm.onnx"
    data class Turn(val start: Double, val end: Double, val speakerId: Int)
    data class Observation(val window: Int, val vector: FloatArray)
    data class LocalWindow(val offset: Int, val masks: IntArray, val observations: IntArray)
    interface Backend {
        fun segment(pcm: FloatArray): FloatArray
        fun embed(pcm: FloatArray): FloatArray
    }
    fun powerset(scores: FloatArray): IntArray {
        require(scores.size == FRAMES * 7 && scores.all { it.isFinite() })
        val masks = intArrayOf(0,1,2,4,3,5,6)
        return IntArray(FRAMES) { i ->
            var best = 0
            for (j in 1..6) if (scores[i*7+j] > scores[i*7+best]) best = j
            masks[best]
        }
    }
    fun unit(v: FloatArray): FloatArray {
        require(v.size == 192)
        val norm = sqrt(v.sumOf { it.toDouble()*it })
        require(norm.isFinite() && norm > 1e-6)
        return FloatArray(v.size) { (v[it]/norm).toFloat() }
    }
    fun soloAudio(pcm: FloatArray, offset: Int, masks: IntArray, local: Int): FloatArray {
        val result = FloatArray(WINDOW)
        var total = 0
        for (i in masks.indices) if (masks[i] == 1 shl local) {
            val a = min(pcm.size, offset + CENTER + i*FRAME - FRAME/2)
            val b = min(pcm.size, a + FRAME)
            pcm.copyInto(result, total, a, b)
            total += b-a
        }
        return if (total >= RATE/2) result.copyOf(total) else FloatArray(0)
    }
    fun cluster(items: List<Observation>, threshold: Float = 0.6f, checkCancelled: () -> Unit = {}): IntArray {
        val n = items.size
        require(n <= 2200)
        val d = FloatArray(n*n)
        val size = IntArray(n) { 1 }
        val parent = IntArray(n) { it }
        val active = BooleanArray(n) { true }
        val vectors = items.map { unit(it.vector) }
        for (i in 0 until n) {
            checkCancelled()
            for (j in i+1 until n) {
                var dot = 0.0
                for (k in 0 until 192) dot += vectors[i][k].toDouble()*vectors[j][k]
                val distance = if (items[i].window == items[j].window) Float.POSITIVE_INFINITY else max(0.0,1-dot).toFloat()
                d[i*n+j]=distance; d[j*n+i]=distance
            }
        }
        val near = IntArray(n) { -1 }; val best = FloatArray(n) { Float.POSITIVE_INFINITY }
        fun refresh(i: Int) {
            near[i] = -1; best[i] = Float.POSITIVE_INFINITY
            for (j in 0 until n) if (i != j && active[j] && d[i*n+j] < best[i]) { near[i]=j; best[i]=d[i*n+j] }
        }
        for (i in 0 until n) refresh(i)
        while (true) {
            checkCancelled()
            var a = -1; var distance = Float.POSITIVE_INFINITY
            for (i in 0 until n) if (active[i] && best[i] < distance) { a=i; distance=best[i] }
            if (a < 0 || distance > threshold) break
            val b = near[a]; val keep = min(a,b); val drop = max(a,b)
            for (i in 0 until n) if (active[i] && i != keep && i != drop) {
                val merged = ((d[keep*n+i].toDouble()*size[keep]+d[drop*n+i].toDouble()*size[drop])/(size[keep]+size[drop])).toFloat()
                d[keep*n+i]=merged; d[i*n+keep]=merged
            }
            size[keep]+=size[drop]; parent[drop]=keep; active[drop]=false
            for (i in 0 until n) if (active[i]) {
                if (i==keep || near[i]==keep || near[i]==drop) refresh(i)
                else if (d[i*n+keep] < best[i]) { near[i]=keep; best[i]=d[i*n+keep] }
            }
        }
        val ids = mutableMapOf<Int,Int>()
        return IntArray(n) { i -> var root=i; while(parent[root]!=root) root=parent[root]; ids.getOrPut(root){ids.size+1} }
    }
    fun stitch(windows: List<LocalWindow>, ids: IntArray, samples: Int, checkCancelled: () -> Unit = {}): List<Turn> {
        val turns = mutableListOf<Turn>(); val open = mutableMapOf<Int,Int>()
        var left = 0; var right = 0
        val weights = mutableMapOf<Int,Double>()
        for (pos in 0 until samples step FRAME) {
            if (pos % (FRAME*100) == 0) checkCancelled()
            val center = min(samples - 1, pos + FRAME/2)
            while(right < windows.size && windows[right].offset <= center) right++
            while(left < right && windows[left].offset+WINDOW <= center) left++
            weights.clear(); var total=0.0; var count=0.0
            for (i in left until right) {
                val w=windows[i]; val rel=center-w.offset
                val frame=floor((rel-CENTER).toDouble()/FRAME+0.5).toInt().coerceIn(0,FRAMES-1)
                val weight=max(0.05,1-abs(rel-WINDOW/2).toDouble()/(WINDOW/2))
                val mask=w.masks[frame]; total+=weight; val seen=mutableSetOf<Int>()
                for(k in 0..2) if(mask and (1 shl k) != 0) {
                    count+=weight
                    val id=ids.getOrNull(w.observations[k])
                    if(id!=null && seen.add(id)) weights[id]=(weights[id]?:0.0)+weight
                }
            }
            val wanted=if(total>0) min(2,floor(count/total+0.5).toInt()) else 0
            val chosen=weights.entries.sortedWith(compareByDescending<Map.Entry<Int,Double>>{it.value}.thenBy{it.key}).filter{it.value>=total*0.25}.take(wanted).map{it.key}.toSet()
            val it=open.iterator()
            while(it.hasNext()) { val e=it.next(); if(e.key !in chosen) { turns+=Turn(e.value.toDouble()/RATE,pos.toDouble()/RATE,e.key); it.remove() } }
            for(id in chosen) open.putIfAbsent(id,pos)
        }
        for((id,start) in open) turns+=Turn(start.toDouble()/RATE,samples.toDouble()/RATE,id)
        val order=mutableMapOf<Int,Int>()
        return turns.sortedWith(compareBy<Turn>{it.start}.thenBy{it.speakerId}).map{it.copy(speakerId=order.getOrPut(it.speakerId){order.size+1})}
    }
    fun run(pcm: FloatArray, backend: Backend, progress: (Double)->Unit = {}, checkCancelled: ()->Unit = {}): List<Turn> {
        require(pcm.size <= 1800*RATE)
        if(pcm.isEmpty()) return emptyList()
        val count=max(1,ceil((pcm.size-WINDOW).toDouble()/HOP).toInt()+1)
        val windows=mutableListOf<LocalWindow>(); val vectors=mutableListOf<Observation>()
        for(i in 0 until count) {
            checkCancelled()
            val offset=i*HOP; val chunk=FloatArray(WINDOW)
            pcm.copyInto(chunk,0,offset,min(pcm.size,offset+WINDOW))
            val masks=powerset(backend.segment(chunk)); val observations=IntArray(3){-1}
            for(local in 0..2) {
                checkCancelled()
                val solo=soloAudio(pcm,offset,masks,local)
                if(solo.isNotEmpty()) { observations[local]=vectors.size; vectors+=Observation(i,unit(backend.embed(solo))) }
            }
            windows+=LocalWindow(offset,masks,observations); progress((i+1).toDouble()/count*0.95)
        }
        val result=stitch(windows,cluster(vectors,checkCancelled=checkCancelled),pcm.size,checkCancelled)
        progress(1.0); return result
    }
    data class Word(val text: String, val start: Double?, val end: Double?, val join: Boolean = false)
    data class SpeakerWord(val word: Word, val speakerId: Int?)
    fun assignWords(words: List<Word>, turns: List<Turn>): List<SpeakerWord> {
        var previous: Int? = null; var cursor=0
        return words.map { w ->
            val a=w.start; val b=w.end
            if(w.join && (a==null || !a.isFinite() || a==b)) return@map SpeakerWord(w,previous)
            if(a==null || b==null || !a.isFinite() || !b.isFinite() || b<=a) return@map SpeakerWord(w,null)
            while(cursor<turns.size && turns[cursor].end<=a) cursor++
            val durations=mutableMapOf<Int,Double>(); var i=cursor
            while(i<turns.size && turns[i].start<b) {
                val t=turns[i++]; val overlap=max(0.0,min(b,t.end)-max(a,t.start))
                if(overlap>0) durations[t.speakerId]=(durations[t.speakerId]?:0.0)+overlap
            }
            val ranked=durations.entries.sortedWith(compareByDescending<Map.Entry<Int,Double>>{it.value}.thenBy{it.key})
            previous=if(ranked.isNotEmpty() && ranked[0].value>=(b-a)*0.4 && (ranked.size==1 || ranked[0].value>ranked[1].value+(b-a)*0.1)) ranked[0].key else null
            SpeakerWord(w,previous)
        }
    }
}
