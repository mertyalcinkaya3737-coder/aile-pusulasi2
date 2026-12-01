package com.ailepusulasi.app.stream

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.ListenerRegistration
import org.webrtc.AudioTrack
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** İzleyici cihaz tarafı: offer'ı alır, answer üretir, gelen videoyu SurfaceViewRenderer'a basar. */
class StreamViewer(
    context: Context,
    private val familyId: String,
    private val renderer: SurfaceViewRenderer,
    private val onStatus: (String) -> Unit,
    private val audioOnly: Boolean = false,
    private val screenShare: Boolean = false
) {
    private val appContext = context.applicationContext
    private val factory = WebRtcProvider.factory(appContext)
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var familyListener: ListenerRegistration? = null
    private var sessionListener: ListenerRegistration? = null
    private var candidateListener: ListenerRegistration? = null

    private var pc: PeerConnection? = null
    private var remoteVideo: VideoTrack? = null
    @Volatile private var hasRemoteVideo = false
    private var currentSessionId: String? = null
    private var staleSessionId: String? = null
    private var offerHandled = false
    private var remoteSet = false
    private val pending = mutableListOf<IceCandidate>()

    fun start() {
        status(when {
            audioOnly -> "Tek yönlü ses onayı bekleniyor…"
            screenShare -> "Ekran paylaşımı onayı bekleniyor…"
            else -> "Kamera onayı bekleniyor…"
        })
        StreamSignaling.familyRef(familyId).update(
            mapOf(
                StreamSignaling.FIELD_REQUEST_MODE to when {
                    audioOnly -> StreamSignaling.MODE_AUDIO
                    screenShare -> StreamSignaling.MODE_SCREEN
                    else -> StreamSignaling.MODE_CAMERA
                },
                StreamSignaling.FIELD_REQUEST to true,
                StreamSignaling.FIELD_DENIED to false
            )
        )
        familyListener = StreamSignaling.familyRef(familyId).addSnapshotListener { snap, _ ->
            snap ?: return@addSnapshotListener
            if (snap.getBoolean(StreamSignaling.FIELD_DENIED) == true) {
                status("Çocuk cihazındaki kullanıcı isteği reddetti")
            }
            val active = snap.getBoolean(StreamSignaling.FIELD_ACTIVE) == true
            val sid = snap.getString(StreamSignaling.FIELD_SESSION_ID)
            if (active && sid != null) {
                if (sid != currentSessionId && sid != staleSessionId) join(sid)
            } else {
                if (currentSessionId != null) {
                    status("Yayın sona erdi")
                    closePeer()
                }
                staleSessionId = null
            }
        }
    }

    fun setFacing(front: Boolean) {
        StreamSignaling.familyRef(familyId).update(
            mapOf(
                StreamSignaling.FIELD_FACING to if (front) "front" else "back",
                StreamSignaling.FIELD_TORCH to false
            )
        )
    }

    fun setTorch(enabled: Boolean) {
        if (!audioOnly) StreamSignaling.familyRef(familyId)
            .update(StreamSignaling.FIELD_TORCH, enabled)
    }

    /** Dinleyicileri kapatır; kamera cihazına da yayını durdurması için istek gönderir. */
    fun stop() {
        familyListener?.remove()
        familyListener = null
        closePeer()
        StreamSignaling.familyRef(familyId).update(
            mapOf(StreamSignaling.FIELD_REQUEST to false, StreamSignaling.FIELD_DENIED to false)
        )
    }

    private fun join(sid: String) {
        closePeer()
        currentSessionId = sid
        offerHandled = false
        remoteSet = false
        hasRemoteVideo = false
        synchronized(lock) { pending.clear() }
        status("Bağlanılıyor…")

        sessionListener = StreamSignaling.sessionRef(familyId, sid).addSnapshotListener { snap, _ ->
            snap ?: return@addSnapshotListener
            if (offerHandled) return@addSnapshotListener
            val offer = snap.get("offer") as? Map<*, *> ?: return@addSnapshotListener
            if (snap.get("answer") != null) {
                // Eski izleyiciye ait, zaten cevaplanmış oturum -> yayını yeniden başlat
                staleSessionId = sid
                closePeer()
                restartRequest()
                return@addSnapshotListener
            }
            offerHandled = true
            handleOffer(sid, offer["sdp"] as? String ?: return@addSnapshotListener)
        }

        candidateListener = StreamSignaling.sessionRef(familyId, sid)
            .collection(StreamSignaling.CAMERA_CANDIDATES)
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

    private fun handleOffer(sid: String, sdp: String) {
        // Metered STUN/TURN + ICE.ALL + GATHER_CONTINUALLY (mobil veri geçişleri için)
        val config = WebRtcProvider.rtcConfig()
        val peer = factory.createPeerConnection(config, object : SimplePcObserver() {
            override fun onIceCandidate(candidate: IceCandidate) {
                StreamSignaling.sessionRef(familyId, sid)
                    .collection(StreamSignaling.VIEWER_CANDIDATES)
                    .add(StreamSignaling.candidateToMap(candidate))
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track()
                when (track) {
                    is VideoTrack -> {
                        if (!audioOnly) {
                            hasRemoteVideo = true
                            remoteVideo = track
                            track.setEnabled(true)
                            track.addSink(renderer)
                        }
                    }
                    // Ses, WebRTC tarafından otomatik çalınır; sadece açık olduğundan emin ol
                    is AudioTrack -> track.setEnabled(true)
                    else -> {}
                }
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                when (newState) {
                    PeerConnection.PeerConnectionState.CONNECTED ->
                        status(when {
                            audioOnly -> "Tek yönlü ses yayını dinleniyor"
                            screenShare -> "Çocuk cihazının ekranı paylaşılıyor"
                            else -> "Canlı kamera yayını izleniyor"
                        })
                    PeerConnection.PeerConnectionState.DISCONNECTED -> status("Bağlantı zayıf…")
                    PeerConnection.PeerConnectionState.FAILED -> status("Bağlantı kurulamadı")
                    else -> {}
                }
            }
        }) ?: return
        pc = peer

        peer.setRemoteDescription(object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                flushCandidates(peer)
                peer.createAnswer(object : SimpleSdpObserver() {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        peer.setLocalDescription(SimpleSdpObserver(), desc)
                        StreamSignaling.sessionRef(familyId, sid)
                            .update("answer", StreamSignaling.sdpToMap(desc))
                    }

                    override fun onCreateFailure(error: String?) {
                        Log.e(TAG, "createAnswer: $error")
                    }
                }, MediaConstraints())
            }

            override fun onSetFailure(error: String?) {
                Log.e(TAG, "setRemoteDescription: $error")
            }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun flushCandidates(peer: PeerConnection) {
        synchronized(lock) {
            remoteSet = true
            pending.forEach { peer.addIceCandidate(it) }
            pending.clear()
        }
    }

    /** İsteği kapatıp açarak kamera cihazından taze bir oturum ister. */
    private fun restartRequest() {
        val ref = StreamSignaling.familyRef(familyId)
        ref.update(StreamSignaling.FIELD_REQUEST, false)
        main.postDelayed({
            ref.update(mapOf(StreamSignaling.FIELD_REQUEST to true, StreamSignaling.FIELD_DENIED to false))
        }, 1500)
    }

    private fun closePeer() {
        sessionListener?.remove(); sessionListener = null
        candidateListener?.remove(); candidateListener = null
        remoteVideo?.removeSink(renderer); remoteVideo = null
        hasRemoteVideo = false
        pc?.close(); pc?.dispose(); pc = null
        currentSessionId = null
        main.post { renderer.clearImage() }
    }

    private fun status(text: String) = main.post { onStatus(text) }

    private companion object {
        const val TAG = "StreamViewer"
    }
}
