package com.ailepusulasi.app.stream

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.ListenerRegistration
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SessionDescription
import java.util.UUID

/**
 * Kamera cihazı tarafı: kamera + mikrofonu (ya da sadece mikrofonu) WebRTC ile yayınlar
 * (offer'ı bu taraf oluşturur). Ana thread'den çağrılmalıdır.
 */
class CameraStreamer(
    private val appContext: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val familyId: String,
    private val onFailed: () -> Unit
) {
    private val factory: PeerConnectionFactory = WebRtcProvider.factory(appContext)

    private var pc: PeerConnection? = null
    private var localMedia: LocalMedia? = null

    private var sessionId: String? = null
    private var sessionListener: ListenerRegistration? = null
    private var candidateListener: ListenerRegistration? = null

    private val lock = Any()
    private val pending = mutableListOf<IceCandidate>()
    private var remoteSet = false
    private var answerApplied = false
    private var stopped = false

    /**
     * @param audioOnly true ise kamera hiç açılmaz, sadece mikrofon yayınlanır.
     *                  false ise kamera + mikrofon yayınlanır.
     */
    fun start(front: Boolean, audioOnly: Boolean = false) {
        val media = WebRtcProvider.createLocalMedia(
            context = appContext,
            lifecycleOwner = lifecycleOwner,
            front = front,
            audioOnly = audioOnly,
            width = VIDEO_WIDTH,
            height = VIDEO_HEIGHT,
            fps = VIDEO_FPS
        )
        startWithMedia(media, if (audioOnly) "audio" else "camera")
    }

    /** Android MediaProjection onayı verilmiş ekran yakalama Intent'iyle ekranı yayınlar. */
    fun startScreen(projectionResultData: Intent) {
        val media = WebRtcProvider.createScreenMedia(
            context = appContext,
            projectionResultData = projectionResultData,
            onProjectionStopped = { if (!stopped) onFailed() },
            fps = SCREEN_FPS
        )
        startWithMedia(media, "screen")
    }

    private fun startWithMedia(media: LocalMedia, source: String) {
        val sid = UUID.randomUUID().toString()
        sessionId = sid
        Log.d(TAG, "Yayın başlıyor (source=$source)")
        localMedia = media

        val config = WebRtcProvider.rtcConfig()
        val peer = factory.createPeerConnection(config, object : SimplePcObserver() {
            override fun onIceCandidate(candidate: IceCandidate) {
                StreamSignaling.sessionRef(familyId, sid)
                    .collection(StreamSignaling.CAMERA_CANDIDATES)
                    .add(StreamSignaling.candidateToMap(candidate))
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                Log.d(TAG, "Bağlantı durumu: $newState")
                if (newState == PeerConnection.PeerConnectionState.FAILED ||
                    newState == PeerConnection.PeerConnectionState.CLOSED
                ) {
                    if (!stopped) onFailed()
                }
            }
        })
        if (peer == null) {
            media.release()
            localMedia = null
            onFailed()
            return
        }
        pc = peer
        media.attachTo(peer)

        peer.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(desc: SessionDescription) {
                peer.setLocalDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() = publishOffer(sid, desc)
                    override fun onSetFailure(error: String?) {
                        Log.e(TAG, "setLocalDescription: $error"); onFailed()
                    }
                }, desc)
            }

            override fun onCreateFailure(error: String?) {
                Log.e(TAG, "createOffer: $error"); onFailed()
            }
        }, MediaConstraints())
    }

    private fun publishOffer(sid: String, offer: SessionDescription) {
        StreamSignaling.sessionRef(familyId, sid)
            .set(
                mapOf(
                    "offer" to StreamSignaling.sdpToMap(offer),
                    "createdAt" to FieldValue.serverTimestamp()
                )
            )
            .addOnSuccessListener {
                if (stopped) return@addOnSuccessListener
                // Offer hazır olduktan SONRA izleyiciye "yayın aktif" sinyali ver
                StreamSignaling.familyRef(familyId).update(
                    mapOf(
                        StreamSignaling.FIELD_SESSION_ID to sid,
                        StreamSignaling.FIELD_ACTIVE to true
                    )
                )
                listenForAnswer(sid)
                listenForViewerCandidates(sid)
            }
            .addOnFailureListener {
                Log.e(TAG, "Offer yazılamadı", it); onFailed()
            }
    }

    private fun listenForAnswer(sid: String) {
        sessionListener = StreamSignaling.sessionRef(familyId, sid).addSnapshotListener { snap, _ ->
            val answer = snap?.get("answer") as? Map<*, *> ?: return@addSnapshotListener
            if (answerApplied) return@addSnapshotListener
            val sdp = answer["sdp"] as? String ?: return@addSnapshotListener
            answerApplied = true
            val peer = pc ?: return@addSnapshotListener
            peer.setRemoteDescription(object : SimpleSdpObserver() {
                override fun onSetSuccess() = flushCandidates(peer)
                override fun onSetFailure(error: String?) {
                    Log.e(TAG, "setRemoteDescription: $error")
                }
            }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
        }
    }

    private fun listenForViewerCandidates(sid: String) {
        candidateListener = StreamSignaling.sessionRef(familyId, sid)
            .collection(StreamSignaling.VIEWER_CANDIDATES)
            .addSnapshotListener { snap, _ ->
                snap ?: return@addSnapshotListener
                for (change in snap.documentChanges) {
                    if (change.type != DocumentChange.Type.ADDED) continue
                    @Suppress("UNCHECKED_CAST")
                    val ic = StreamSignaling.mapToCandidate(change.document.data as Map<String, Any?>)
                        ?: continue
                    synchronized(lock) {
                        val peer = pc
                        if (remoteSet && peer != null) peer.addIceCandidate(ic) else pending.add(ic)
                    }
                }
            }
    }

    private fun flushCandidates(peer: PeerConnection) {
        synchronized(lock) {
            remoteSet = true
            pending.forEach { peer.addIceCandidate(it) }
            pending.clear()
        }
    }

    /** Yayın sırasında ön/arka kamera değişimi (Firestore camera_facing alanından gelir). */
    fun setFacing(front: Boolean) {
        localMedia?.setFacing(front)
    }

    fun setTorch(enabled: Boolean) {
        localMedia?.setTorch(enabled)
    }

    fun stop() {
        if (stopped) return
        stopped = true
        sessionListener?.remove()
        candidateListener?.remove()
        try {
            pc?.close()
            pc?.dispose()
        } catch (e: Exception) {
            Log.e(TAG, "stop", e)
        }
        pc = null
        // Track/kaynaklar PeerConnection dispose edildikten SONRA serbest bırakılır
        localMedia?.release()
        localMedia = null
        StreamSignaling.familyRef(familyId)
            .update(StreamSignaling.FIELD_ACTIVE, false)
    }

    private companion object {
        const val TAG = "CameraStreamer"
        const val VIDEO_WIDTH = 640
        const val VIDEO_HEIGHT = 480
        const val VIDEO_FPS = 20
        const val SCREEN_FPS = 12
    }
}
