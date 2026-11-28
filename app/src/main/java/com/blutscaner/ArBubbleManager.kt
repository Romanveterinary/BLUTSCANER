package com.blutscaner

import android.content.Context
import android.graphics.Color
import android.widget.TextView
import com.google.ar.core.Pose
import com.google.ar.core.TrackingState
import com.google.ar.sceneform.AnchorNode
import com.google.ar.sceneform.Node
import com.google.ar.sceneform.math.Quaternion
import com.google.ar.sceneform.math.Vector3
import com.google.ar.sceneform.rendering.MaterialFactory
import com.google.ar.sceneform.rendering.ShapeFactory
import com.google.ar.sceneform.rendering.ViewRenderable
import com.google.ar.sceneform.ux.ArFragment
import kotlin.math.abs

enum class DirectionHint {
    NONE,
    AT_PEAK,
    STRAIGHT,
    LEFT,
    RIGHT,
    BEHIND
}

data class FrameGuidance(
    val isTracking: Boolean,
    val direction: DirectionHint,
    val distanceMeters: Float
)

class ArBubbleManager(
    private val context: Context,
    private val arFragment: ArFragment
) {

    private data class BubbleEntry(
        val anchorNode: AnchorNode,
        val labelNode: Node,
        val labelView: ViewRenderable
    )

    private val bubbles = mutableMapOf<String, BubbleEntry>()
    private val requestVersion = mutableMapOf<String, Int>()
    private val creatingIds = mutableSetOf<String>()

    private var guideLineNode: Node? = null
    private var guideLineReady = false
    private var guideLineCreating = false

    fun placeOrMoveBubble(
        id: String,
        displayTitle: String,
        peakRssi: Int,
        androidColorInt: Int
    ) {
        val sceneView = arFragment.arSceneView ?: return
        val frame = sceneView.arFrame ?: return
        if (frame.camera.trackingState != TrackingState.TRACKING) return

        // Захист від спаму паралельних побудов для одного пристрою
        if (creatingIds.contains(id)) return

        val version = (requestVersion[id] ?: 0) + 1
        requestVersion[id] = version
        creatingIds.add(id)

        val cameraPose = frame.camera.pose
        val posArray = cameraPose.translation
        val forward = floatArrayOf(0f, -0.05f, -0.45f)
        val transformed = FloatArray(3)
        cameraPose.rotateVector(forward, 0, transformed, 0)

        val anchorPose = Pose.makeTranslation(
            posArray[0] + transformed[0],
            posArray[1] + transformed[1],
            posArray[2] + transformed[2]
        )

        val sphereRadius = when {
            peakRssi >= -45 -> 0.11f
            peakRssi >= -60 -> 0.08f
            peakRssi >= -75 -> 0.055f
            else -> 0.04f
        }

        val arColor = com.google.ar.sceneform.rendering.Color(
            Color.red(androidColorInt) / 255f,
            Color.green(androidColorInt) / 255f,
            Color.blue(androidColorInt) / 255f
        )

        MaterialFactory.makeOpaqueWithColor(context, arColor)
            .thenAccept { material ->
                ViewRenderable.builder()
                    .setView(context, R.layout.ar_label)
                    .build()
                    .thenAccept { viewRenderable ->
                        creatingIds.remove(id)

                        // Якщо поки будувалося, був скид або новіший запит — ігноруємо
                        if (requestVersion[id] != version) return@thenAccept

                        val currentSceneView = arFragment.arSceneView ?: return@thenAccept
                        val currentFrame = currentSceneView.arFrame ?: return@thenAccept
                        if (currentFrame.camera.trackingState != TrackingState.TRACKING) return@thenAccept

                        val session = currentSceneView.session ?: return@thenAccept
                        val anchor = try {
                            session.createAnchor(anchorPose)
                        } catch (_: Exception) {
                            return@thenAccept
                        }

                        // Видаляємо попередню бульку цього пристрою перед створенням нової
                        removeBubble(id)

                        val textView = viewRenderable.view.findViewById<TextView>(R.id.tv_ar_label)
                        textView.text = "$displayTitle\nПік: $peakRssi dBm"

                        val anchorNode = AnchorNode(anchor).apply {
                            setParent(currentSceneView.scene)
                        }

                        val sphereNode = Node().apply {
                            setParent(anchorNode)
                            renderable = ShapeFactory.makeSphere(sphereRadius, Vector3.zero(), material)
                        }
                        // Явно використовуємо посилання, щоб уникнути попереджень про невикористану змінну
                        sphereNode.isEnabled = true

                        val labelNode = Node().apply {
                            setParent(anchorNode)
                            renderable = viewRenderable
                            localScale = Vector3(0.55f, 0.55f, 0.55f)
                            localPosition = Vector3(0f, sphereRadius + 0.09f, 0f)
                        }

                        bubbles[id] = BubbleEntry(anchorNode, labelNode, viewRenderable)
                    }
                    .exceptionally {
                        creatingIds.remove(id)
                        null
                    }
            }
            .exceptionally {
                creatingIds.remove(id)
                null
            }
    }

    fun updateBubbleLabel(id: String, displayTitle: String, peakRssi: Int) {
        val entry = bubbles[id] ?: return
        val tv = entry.labelView.view.findViewById<TextView>(R.id.tv_ar_label)
        tv?.text = "$displayTitle\nПік: $peakRssi dBm"
    }

    fun hasBubble(id: String): Boolean = bubbles.containsKey(id)

    fun onFrameUpdate(targetId: String?): FrameGuidance {
        val sceneView = arFragment.arSceneView ?: return FrameGuidance(false, DirectionHint.NONE, 0f)
        val frame = sceneView.arFrame ?: return FrameGuidance(false, DirectionHint.NONE, 0f)
        val isTracking = frame.camera.trackingState == TrackingState.TRACKING
        if (!isTracking) {
            hideGuideLine()
            return FrameGuidance(false, DirectionHint.NONE, 0f)
        }

        val cameraPose = frame.camera.pose
        val camPos = Vector3(cameraPose.tx(), cameraPose.ty(), cameraPose.tz())

        // 1. Billboarding — усі підписи завжди дивляться на камеру
        bubbles.values.forEach { entry ->
            val toCam = Vector3.subtract(camPos, entry.labelNode.worldPosition)
            if (toCam.lengthSquared() > 0.0001f) {
                entry.labelNode.worldRotation = Quaternion.lookRotation(toCam, Vector3.up())
            }
        }

        // 2. 3D-лінія та 2D-підказка напрямку до пікової бульки цілі
        val targetEntry = if (targetId != null) bubbles[targetId] else null
        if (targetEntry == null) {
            hideGuideLine()
            return FrameGuidance(true, DirectionHint.NONE, 0f)
        }

        val targetPos = targetEntry.anchorNode.worldPosition
        val toTargetWorld = Vector3.subtract(targetPos, camPos)
        val distanceMeters = toTargetWorld.length()

        updateGuideLine(cameraPose, camPos, targetPos, distanceMeters)

        if (distanceMeters < 0.45f) {
            return FrameGuidance(true, DirectionHint.AT_PEAK, distanceMeters)
        }

        // Переводимо вектор до цілі в локальні координати камери (-Z вперед, +X праворуч)
        val worldVec = floatArrayOf(toTargetWorld.x, toTargetWorld.y, toTargetWorld.z)
        val localVec = FloatArray(3)
        cameraPose.inverse().rotateVector(worldVec, 0, localVec, 0)

        val localX = localVec[0]
        val localZ = localVec[2]

        val hint = when {
            localZ > 0.1f -> DirectionHint.BEHIND
            abs(localX) < abs(localZ) * 0.45f -> DirectionHint.STRAIGHT
            localX < 0f -> DirectionHint.LEFT
            else -> DirectionHint.RIGHT
        }

        return FrameGuidance(true, hint, distanceMeters)
    }

    private fun updateGuideLine(
        cameraPose: Pose,
        camPos: Vector3,
        targetPos: Vector3,
        distanceToCamera: Float
    ) {
        if (!guideLineReady) {
            ensureGuideLineCreated()
            return
        }
        val lineNode = guideLineNode ?: return

        if (distanceToCamera < 0.35f) {
            lineNode.isEnabled = false
            return
        }

        // Початок лінії — трохи нижче центру перед камерою, щоб не затуляти огляд
        val startOffsetLocal = floatArrayOf(0f, -0.14f, -0.25f)
        val startOffsetWorld = FloatArray(3)
        cameraPose.rotateVector(startOffsetLocal, 0, startOffsetWorld, 0)

        val startPos = Vector3(
            camPos.x + startOffsetWorld[0],
            camPos.y + startOffsetWorld[1],
            camPos.z + startOffsetWorld[2]
        )

        val diff = Vector3.subtract(targetPos, startPos)
        val length = diff.length()
        if (length < 0.1f) {
            lineNode.isEnabled = false
            return
        }

        val midPoint = Vector3.add(startPos, targetPos).scaled(0.5f)
        val lookRot = Quaternion.lookRotation(diff.normalized(), Vector3.up())
        // Циліндр у Sceneform витягнутий уздовж осі Y, тому повертаємо на 90° по X
        val alignCylinder = Quaternion.multiply(lookRot, Quaternion.axisAngle(Vector3(1f, 0f, 0f), 90f))

        lineNode.isEnabled = true
        lineNode.worldPosition = midPoint
        lineNode.worldRotation = alignCylinder
        lineNode.localScale = Vector3(1f, length, 1f)
    }

    private fun ensureGuideLineCreated() {
        if (guideLineReady || guideLineCreating) return
        val scene = arFragment.arSceneView?.scene ?: return
        guideLineCreating = true

        val lineColor = com.google.ar.sceneform.rendering.Color(0.0f, 0.9f, 0.46f)
        MaterialFactory.makeOpaqueWithColor(context, lineColor)
            .thenAccept { material ->
                guideLineCreating = false
                val cylinder = ShapeFactory.makeCylinder(0.007f, 1.0f, Vector3.zero(), material)
                val node = Node().apply {
                    setParent(scene)
                    renderable = cylinder
                    isEnabled = false
                }
                guideLineNode = node
                guideLineReady = true
            }
            .exceptionally {
                guideLineCreating = false
                null
            }
    }

    private fun hideGuideLine() {
        guideLineNode?.isEnabled = false
    }

    fun removeBubble(id: String) {
        val entry = bubbles.remove(id) ?: return
        entry.anchorNode.anchor?.detach()
        entry.anchorNode.setParent(null)
    }

    fun keepOnly(targetId: String) {
        val keysToRemove = bubbles.keys.filter { it != targetId }
        keysToRemove.forEach { removeBubble(it) }
    }

    fun clearAll() {
        val allKeys = bubbles.keys.toList()
        allKeys.forEach { removeBubble(it) }
        creatingIds.clear()
        requestVersion.clear()
        hideGuideLine()
    }
}
