package com.ailepusulasi.app.stream

import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import org.webrtc.IceCandidate
import org.webrtc.SessionDescription

/**
 * Firestore şeması:
 *
 * families/{familyId}                       (alanlar)
 *   stream_request: Boolean   -> izleyici true yapar; çocuk cihazında yerel onay sorulur
 *   stream_denied: Boolean    -> çocuk isteği reddettiğinde true olur
 *   stream_active: Boolean    -> kamera cihazı, yayın hazırken true yapar
 *   currentSessionId: String  -> aktif WebRTC oturumu
 *   camera_facing: "front" | "back"
 *
 * families/{familyId}/stream_sessions/{sessionId}   { offer, answer, createdAt }
 *   cameraCandidates/{id}     -> kamera cihazının ICE adayları
 *   viewerCandidates/{id}     -> izleyicinin ICE adayları
 */
object StreamSignaling {
    const val FAMILIES = "families"
    const val FIELD_REQUEST = "stream_request"
    const val FIELD_ACTIVE = "stream_active"
    const val FIELD_DENIED = "stream_denied"
    const val FIELD_SESSION_ID = "currentSessionId"
    const val FIELD_FACING = "camera_facing"
    const val FIELD_TORCH = "camera_torch"
    const val FIELD_REQUEST_MODE = "stream_mode"
    const val MODE_CAMERA = "camera"
    const val MODE_AUDIO = "audio"
    const val MODE_SCREEN = "screen"
    const val EXTRA_STREAM_MODE = "streamMode"

    const val SESSIONS = "stream_sessions"
    const val CAMERA_CANDIDATES = "cameraCandidates"
    const val VIEWER_CANDIDATES = "viewerCandidates"

    const val EXTRA_FAMILY_ID = "familyId"

    private val db get() = FirebaseFirestore.getInstance()

    fun familyRef(familyId: String): DocumentReference =
        db.collection(FAMILIES).document(familyId)

    fun sessionRef(familyId: String, sessionId: String): DocumentReference =
        familyRef(familyId).collection(SESSIONS).document(sessionId)

    fun sdpToMap(d: SessionDescription): Map<String, Any> =
        mapOf("type" to d.type.canonicalForm(), "sdp" to d.description)

    fun candidateToMap(c: IceCandidate): Map<String, Any?> = mapOf(
        "sdpMid" to c.sdpMid,
        "sdpMLineIndex" to c.sdpMLineIndex,
        "candidate" to c.sdp
    )

    fun mapToCandidate(m: Map<String, Any?>): IceCandidate? {
        val cand = m["candidate"] as? String ?: return null
        val mid = m["sdpMid"] as? String
        val idx = (m["sdpMLineIndex"] as? Number)?.toInt() ?: 0
        return IceCandidate(mid, idx, cand)
    }
}
