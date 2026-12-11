package com.mantis.animation.nativebridge

import android.graphics.Bitmap

/** Thin host bridge. The vector model, geometry, rasterizer and export live in C++. */
object NativeEngine {
    init {
        System.loadLibrary("mantis-vector")
    }

    external fun createProject(name: String, width: Int, height: Int, fps: Int)
    external fun loadProject(data: String)
    external fun serializeProject(): String
    external fun setProjectName(name: String)

    external fun frameCount(): Int
    /** Timeline markers; each entry is "frame|name". */
    external fun markerCount(): Int
    external fun markerInfo(index: Int): String
    /** Adds a marker, or renames the one already on that frame. */
    external fun addMarker(frame: Int, name: String): Int
    external fun setMarkerName(index: Int, name: String)
    external fun removeMarker(index: Int)
    external fun currentFrame(): Int
    external fun selectFrame(index: Int)
    external fun addFrame()
    external fun duplicateFrame()
    /** Sets the timeline length; grows by repeating the last pose or trims. */
    external fun setFrameCount(count: Int)
    external fun deleteFrame()
    external fun clearFrames()
    external fun addFrameWithDuration(durationMs: Long)

    external fun addStroke(points: FloatArray, color: Int, width: Float)
    external fun addLine(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float)
    external fun addRect(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float, fill: Boolean)
    external fun addEllipse(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float, fill: Boolean)
    external fun addText(text: String, x: Float, y: Float, size: Float, color: Int)
    external fun fill(color: Int)
    external fun undo()
    external fun redo()
    /** Snapshots the document before a gesture or action; pairs with undo(). */
    external fun pushUndo()

    // Camera channels: 0 x, 1 y, 2 zoom, 3 rotation.
    external fun cameraMatrix(frame: Int): FloatArray
    external fun cameraValue(channel: Int, frame: Int): Float
    external fun cameraChannelHasKeys(channel: Int): Boolean
    external fun setCameraKey(channel: Int, frame: Int, value: Float)
    external fun setCameraBaseValue(channel: Int, value: Float)
    external fun cameraBaseValue(channel: Int): Float
    external fun cameraKeyString(): String
    external fun removeCameraChannelKey(channel: Int, frame: Int)
    external fun removeCameraKeysAt(frame: Int)
    external fun clearCameraKeys()
    external fun setCameraKeyInterp(channel: Int, frame: Int, interp: Int)

    // Reusable actions: a named clip captured from a frame range.
    external fun actionCount(): Int
    /** name|length|key count */
    external fun actionInfo(index: Int): String
    external fun captureAction(name: String, start: Int, end: Int): Int
    external fun applyAction(index: Int, frame: Int)
    /** Recaptures a frame range over an existing action, keeping its name. */
    external fun replaceAction(index: Int, start: Int, end: Int): Int
    external fun renameAction(index: Int, name: String)
    external fun deleteAction(index: Int)
    external fun clear()
    external fun setRuler(enabled: Boolean)

    // Soundtrack reference: file name in the projects folder, duration and a
    // coarse 0-9 amplitude envelope for the timeline (the audio stays on disk).
    external fun setAudio(name: String, durationMs: Int, envelope: String)
    external fun audioName(): String
    external fun audioDurationMs(): Int
    external fun audioEnvelope(): String

    // Images: the document stores file names; the pixels live in a runtime
    // cache that is re-uploaded from disk when a project opens.
    external fun uploadImage(name: String, bitmap: Bitmap)
    external fun clearImages()
    external fun addImage(name: String, x: Float, y: Float, w: Float, h: Float): Int
    /** Names referenced by the document, separated by ';'. */
    external fun imageNames(): String
    /** Project background picture (a file name in the projects folder). */
    external fun setBackgroundImage(name: String)
    external fun backgroundImage(): String
    /** Drop shadow: paper-unit offset and opacity (0 turns it off). */
    external fun setLayerShadow(id: Int, x: Float, y: Float, opacity: Float)
    /** Editor aid: ghost the previous (red) and next (green) frames. */
    external fun setOnionSkin(enabled: Boolean)
    /** Draw and edit the undeformed mesh (useful while a bone pose is active). */
    external fun setEditRestPose(enabled: Boolean)

    external fun render(bitmap: Bitmap, frameIndex: Int)
    /** Export-quality frame: artwork and background only, no editor overlay. */
    external fun renderClean(bitmap: Bitmap, frameIndex: Int)
    /** Text shapes of a frame as `layer \t x \t y \t size \t color \t text` lines. */
    external fun frameTexts(frameIndex: Int): String
    external fun projectWidth(): Int
    external fun projectHeight(): Int
    external fun projectName(): String
    /** Welds, closes and cleans up shapes; returns a human-readable report. */
    external fun repairProject(): String
    external fun projectFps(): Int
    /** Paper background colour (ARGB); saved with the project. */
    external fun setBackground(color: Int)
    external fun background(): Int
    external fun hitTest(x: Float, y: Float): Int
    external fun moveSelected(dx: Float, dy: Float)
    external fun deleteSelected()
    external fun copySelected()
    external fun pasteSelected()

    external fun frameSvg(frameIndex: Int): String
    external fun animatedSvg(): String
    external fun framesEnvelope(): String

    // Vector drawing tools. Geometry stays in C++; these are commands.
    external fun vectorBeginPath(
        x: Float, y: Float, curvature: Int, width: Float,
        hasFill: Boolean, hasOutline: Boolean, fillColor: Int, strokeColor: Int
    ): Int
    external fun vectorAppendPoint(
        x: Float, y: Float, inX: Float, inY: Float, outX: Float, outY: Float,
        curvature: Int, width: Float
    ): Int
    external fun vectorFinishPath(closed: Boolean): Int
    external fun vectorCancelPath()
    external fun vectorAddPrimitive(
        kind: Int, x1: Float, y1: Float, x2: Float, y2: Float, width: Float,
        fill: Boolean, outline: Boolean, fillColor: Int, strokeColor: Int
    ): Int
    external fun vectorAddFreehand(
        points: FloatArray, simplify: Int, sharpCorners: Boolean,
        fill: Boolean, outline: Boolean, fillColor: Int, strokeColor: Int, width: Float
    ): Int
    external fun vectorSelectAt(
        x: Float, y: Float, tolerance: Float, add: Boolean, shapeMode: Boolean
    ): Int
    external fun vectorClearSelection()
    external fun vectorMoveSelected(dx: Float, dy: Float)
    external fun vectorScaleSelected(factor: Float)
    external fun vectorRotateSelected(degrees: Float)
    external fun vectorInsertAnchor(
        x: Float, y: Float, curvature: Int, fixedHandles: Boolean, tolerance: Float
    ): Int
    external fun vectorSetCurvature(pathId: Int, anchorId: Int, curvature: Int)
    external fun vectorSetHandle(
        pathId: Int, anchorId: Int, which: Int, dx: Float, dy: Float, sync: Boolean
    )
    external fun vectorCorrectHandles(pathId: Int, anchorId: Int)
    external fun vectorEraseAt(x: Float, y: Float, radius: Float): Int
    external fun vectorCreateShape(
        fill: Boolean, outline: Boolean, fillColor: Int, strokeColor: Int, width: Float
    ): Int
    external fun vectorSetStyle(
        pathId: Int, fillColor: Int, strokeColor: Int, width: Float,
        hasFill: Boolean, hasOutline: Boolean
    )
    /** Named styles: "name|fill|stroke|width|hasFill|hasOutline". */
    external fun styleCount(): Int
    external fun styleInfo(index: Int): String
    external fun addStyle(name: String): Int
    external fun setStyle(
        index: Int, fillColor: Int, strokeColor: Int, width: Float,
        hasFill: Boolean, hasOutline: Boolean
    )
    /** Which attributes a style overrides; false leaves the shape's own. */
    external fun setStyleDefines(
        index: Int, defineFill: Boolean, defineStroke: Boolean, defineWidth: Boolean
    )
    external fun removeStyle(index: Int)
    external fun setPathStyle(pathId: Int, styleIndex: Int)
    /** Style of a shape, or -1 when it uses its own colours. */
    external fun pathStyle(pathId: Int): Int
    external fun vectorSetPointWidth(pathId: Int, anchorId: Int, width: Float)
    /** Keys the anchor's stroke width (point channel 2) at a frame. */
    external fun vectorSetPointWidthKeyed(
        pathId: Int, anchorId: Int, frame: Int, width: Float
    )
    /** Per-point stroke width; 0 means inherit the path width. */
    external fun vectorPointWidth(pathId: Int, anchorId: Int): Float
    /** Stroke exposure range [start, end] along a path, 0..1. */
    external fun vectorExposure(pathId: Int): FloatArray
    external fun setVectorExposure(pathId: Int, start: Float, end: Float)
    external fun vectorSetPointColor(pathId: Int, anchorId: Int, color: Int)
    external fun vectorSelectConnected()
    external fun vectorFloodSelect(x: Float, y: Float, add: Boolean): Int
    external fun vectorHideSelected()
    external fun vectorShowAll()
    external fun vectorSetSegmentOn(pathId: Int, segId: Int, on: Boolean)
    external fun vectorDeleteSelectedAnchors()
    external fun vectorEraseAtMode(
        x: Float, y: Float, radius: Float, hideEdge: Boolean
    ): Int
    external fun vectorSplitSegment(pathId: Int, segId: Int, t: Float): Int
    external fun vectorRoundCorners(pathId: Int, radius: Float): Int
    external fun vectorMergeSelected(): Int
    external fun vectorImportSvg(svg: String): Int
    external fun vectorOverlay(enabled: Boolean)
    /** Is this layer (incl. switch state) drawn at this frame? */
    external fun layerVisibleAt(id: Int, frame: Int): Boolean
    external fun vectorPathCount(): Int
    /** Anchor ids of a path, in order (stable across frame copies). */
    external fun vectorAnchorUids(pathId: Int): IntArray

    // Point animation: anchor positions as keyed channels.
    /** Keys the selected anchors at a frame; autoKey also creates new tracks. */
    external fun recordPointKeys(frame: Int, autoKey: Boolean)
    /** "anchorUid,channel,frame,easing" for every point key on a layer. */
    external fun pointKeyString(layer: Int): String
    external fun pointChannelValue(layer: Int, uid: Int, channel: Int, frame: Int): Float
    external fun setPointChannelKey(layer: Int, uid: Int, channel: Int, frame: Int, value: Float)
    /** True when the anchor's x (0), y (1) or width (2) channel is keyed. */
    external fun pointChannelHasKeys(layer: Int, uid: Int, channel: Int): Boolean
    /** Rigid-binds selected anchors to a bone; unbind restores automatic weights. */
    external fun bindSelectedPoints(bone: Int)
    external fun unbindSelectedPoints()
    /** Adds one more bone to the selected points' weights (flexi-bind). */
    external fun addSelectedWeight(bone: Int)
    /** Sets one bone's weight on an anchor by uid; 0 removes it. */
    external fun setPointWeight(layer: Int, uid: Int, bone: Int, weight: Float)
    /** Binds one anchor by uid; -1 unbinds. For clients without a selection. */
    external fun setPointBinding(layer: Int, uid: Int, bone: Int)
    external fun removePointKeysAt(layer: Int, frame: Int)
    external fun removePointChannelKey(layer: Int, uid: Int, channel: Int, frame: Int)
    external fun setPointKeyInterp(layer: Int, uid: Int, channel: Int, frame: Int, interp: Int)
    external fun vectorPathLayer(pathId: Int): Int
    external fun vectorSelectedPath(): Int
    external fun vectorSelectedAnchor(): Int
    external fun vectorSelectedSegment(): Int

    // Read-only geometry for the editor overlay. The C++ side keeps all paths;
    // these expose just enough for the canvas to draw anchors, handles and the
    // thin editable path on top of the rendered artwork.
    external fun vectorAnchorData(pathId: Int): FloatArray
    external fun vectorSamplePath(pathId: Int): FloatArray
    external fun vectorPathBounds(pathId: Int): FloatArray
    external fun vectorPathSelected(pathId: Int): Boolean
    external fun vectorAdjustCurvature(
        pathId: Int, anchorId: Int, amount: Float, peaked: Boolean, constrain: Boolean
    )
    external fun vectorTransformSelected(mode: Int, amount: Float)
    external fun vectorReduceSelected(epsilon: Float): Int

    // Style readback and editing helpers used by the reference-style Style
    // panel. vectorPathInfo returns [fillR,fillG,fillB,fillA,
    // strokeR,strokeG,strokeB,strokeA,width,hasFill,hasOutline,closed].
    external fun vectorPathInfo(pathId: Int): FloatArray
    external fun vectorSetClosed(pathId: Int, closed: Boolean)
    external fun vectorSelectInRadius(x: Float, y: Float, radius: Float, add: Boolean): Int
    external fun vectorSelectInRect(
        x0: Float, y0: Float, x1: Float, y1: Float, add: Boolean
    ): Int
    external fun vectorHideSelectedSegment(): Boolean
    external fun vectorWeldSelected(): Int
    external fun vectorMagnet(
        x: Float, y: Float, radius: Float, dx: Float, dy: Float
    ): Int

    /**
     * Renders the frame through the editor view transform into a viewport
     * bitmap. (a,b,c,d,e,f) maps normalised paper coords to screen pixels;
     * strokeScale converts a paper-normalised stroke width to viewport space.
     */
    external fun renderWorkspace(
        bitmap: Bitmap, frameIndex: Int,
        a: Float, b: Float, c: Float, d: Float, e: Float, f: Float,
        strokeScale: Float
    )

    // Layers
    external fun layerCount(): Int
    external fun activeLayer(): Int
    external fun selectLayer(id: Int)
    external fun addLayer(): Int
    external fun deleteLayer(id: Int)
    external fun setLayerVisible(id: Int, visible: Boolean)
    external fun setLayerOpacity(id: Int, opacity: Float)
    external fun moveLayer(id: Int, delta: Int)
    external fun renameLayer(id: Int, name: String)
    external fun setLayerLocked(id: Int, locked: Boolean)
    external fun setLayerColor(id: Int, color: Int)
    /** Parent layer for transform inheritance; -1 detaches. */
    external fun setLayerParent(id: Int, parent: Int)
    /** Mirrors a layer around its origin, like Moho's Flip Layer. */
    external fun setLayerFlip(id: Int, flipH: Boolean, flipV: Boolean)
    /** Soft-focus radius in paper units (0..0.1); 0 turns it off. */
    external fun setLayerBlur(id: Int, value: Float)
    /** Layer blend mode 0..12 (normal, multiply, screen, add, overlay, ...). */
    external fun setLayerBlend(id: Int, mode: Int)
    /** DOF immunity: this layer stays sharp when depth of field is on. */
    external fun setLayerOutline(id: Int, width: Float, color: Int)
    /** Sort this layer's children far-to-near by depth. */
    external fun setLayerDepthSort(id: Int, depth: Boolean, distance: Boolean)
    /** Pin this layer's pivot to a point along another layer's first path. */
    external fun setLayerFollow(id: Int, layer: Int, u: Float, rotate: Boolean)
    /** Pin this layer's pivot to a bone's posed head on another layer. */
    external fun setLayerFollowLocks(id: Int, lockX: Boolean, lockY: Boolean)
    /** Line boil: per-anchor jitter amplitude (paper) and refresh interval. */
    external fun setLayerNoise(id: Int, amp: Float, interval: Int)
    external fun setLayerFollowBone(
        id: Int, layer: Int, bone: Int, rotate: Boolean
    )
    /** Rigidly attach this layer to one bone (100% weight, no flexi blend). */
    external fun setLayerRigidBone(id: Int, layer: Int, bone: Int)
    /** Manual lattice grid on a layer: cols x rows covering the bounds. */
    external fun setLayerLattice(
        id: Int, cols: Int, rows: Int, x0: Float, y0: Float, x1: Float, y1: Float
    )
    /** Lattice interpolation: 0 linear (tutorial), 1 cubic B-spline. */
    external fun setLayerLatticeInterp(id: Int, interp: Int, outside: Int)
    /** Bind a lattice point to a bone with a vertex-group weight (0 removes). */
    external fun setLatticeBone(id: Int, point: Int, bone: Int, weight: Float)
    /** Move one lattice rest point (manual grid shape). */
    external fun setLatticePoint(id: Int, point: Int, x: Float, y: Float)
    external fun clearLayerLattice(id: Int)
    external fun latticeInfo(id: Int): String
    /** Sets the lattice-mask weight of the nearest anchor; returns its path. */
    external fun setAnchorMaskAt(
        id: Int, frameIndex: Int, x: Float, y: Float, mask: Float
    ): Int
    /** Position/scale control parents for a bone (delay reuses angle control's). */
    external fun setBonePosScaleControl(
        id: Int, bone: Int, posParent: Int, posScale: Float,
        scaleParent: Int, scaleScale: Float)
    /** Marks a layer as a bitmap/image layer (no vector drawing into it). */
    external fun setLayerImage(id: Int, value: Boolean)
    external fun setLayerShading(
        id: Int, angle: Float, offset: Float, blur: Float, color: Int
    )
    external fun setLayerDofImmune(id: Int, value: Boolean)
    /** New frames start blank on a frame-by-frame layer. */
    external fun setLayerFrameByFrame(id: Int, value: Boolean)
    /** Turns a layer into a deterministic particle emitter. */
    external fun setParticleLayer(id: Int, enabled: Boolean)
    external fun setParticleSettings(
        id: Int, rate: Float, lifetime: Float, speed: Float, angle: Float,
        spread: Float, gravity: Float, size: Float, color: Int
    )
    /** "enabled|focusDepth|focusRange|focusBlur" for the document. */
    external fun depthOfFieldInfo(): String
    external fun setDepthOfField(enabled: Boolean, depth: Float, range: Float, blur: Float)
    /** Deterministic camera shake amplitude in paper units; 0 is off. */
    external fun cameraShake(): Float
    external fun setCameraShake(amplitude: Float)
    /** Layer comps: "name|entries" per comp. */
    external fun layerCompCount(): Int
    external fun layerCompInfo(index: Int): String
    external fun captureLayerComp(name: String): Int
    /** Applies by layer name; returns matched layer count. */
    external fun applyLayerComp(index: Int): Int
    external fun removeLayerComp(index: Int)
    /** Trailing motion smear length in frames (0..12); 0 turns it off. */
    external fun setLayerSmear(id: Int, frames: Int)
    /** World matrix [a,b,c,d,e,f] of the layer at a frame, parents composed. */
    external fun layerWorldMatrix(id: Int, frame: Int): FloatArray

    /** Mask role inside the group: 0 none, 1 add, 2 subtract. */
    external fun setLayerMask(id: Int, mode: Int)
    /** Invisible masks shape the group but are never drawn; expand grows 1px. */
    external fun setLayerMaskOptions(id: Int, invisible: Boolean, expand: Boolean)
    /** Group base alpha: -1 no masking, 0 reveal all, 1 hide all. */
    external fun setGroupMaskBase(id: Int, base: Int)
    /** Frames that contain content on this layer. */
    external fun layerContentFrames(id: Int): IntArray
    /** Returns name|visible|opacity|parent|locked|color|mask fields|isSwitch. */
    external fun layerInfo(id: Int): String
    /** A switch layer shows one of its children, chosen by the switch channel. */
    external fun setSwitchLayer(id: Int, enabled: Boolean)

    // --- Bones: a skeleton on a layer deforms its artwork and its children.
    /** Adds a bone from head to tail (layer space); parent nests it. Returns its index. */
    external fun addBone(id: Int, x0: Float, y0: Float, x1: Float, y1: Float, parent: Int): Int
    external fun boneCount(id: Int): Int
    /** name|parent|strength */
    external fun boneInfo(id: Int, bone: Int): String
    /**
     * Per bone, 12 floats: parent, rest head x/y, rest tail x/y, pose head x/y,
     * pose tail x/y, strength, angle value, length.
     */
    external fun boneData(id: Int, frame: Int): FloatArray
    external fun selectBone(id: Int, bone: Int)
    external fun selectedBone(): Int
    external fun deleteBone(id: Int, bone: Int)
    external fun setBoneStrength(id: Int, bone: Int, strength: Float)
    /** Aim constraint: this bone points at the target bone's head (-1 off). */
    external fun setBoneTarget(id: Int, bone: Int, target: Int)
    /** Limits the animated angle in radians. */
    external fun setBoneLimits(id: Int, bone: Int, minAngle: Float, maxAngle: Float)
    external fun setBoneLocked(id: Int, bone: Int, locked: Boolean)
    /** Hidden bones still deform but are not drawn. */
    external fun setBoneHidden(id: Int, bone: Int, hidden: Boolean)
    /** Shy bones are hidden and skipped by picking. */
    external fun setBoneShy(id: Int, bone: Int, shy: Boolean)
    /** ARGB colour for the bone overlay; 0 keeps the default. */
    external fun setBoneColor(id: Int, bone: Int, color: Int)
    /** Bones flagged ignored-by-IK are passed through by the IK solver. */
    external fun setBoneIgnoredByIk(id: Int, bone: Int, value: Boolean)
    /** Fixed-angle bones keep their rest world direction. */
    external fun setBoneConstraints(id: Int, bone: Int, value: Boolean)
    external fun setBoneShowLabel(id: Int, bone: Int, value: Boolean)
    external fun setBoneFixedAngle(id: Int, bone: Int, value: Boolean)
    /** Bendy bone segments: 1 = rigid, 16 = the smooth bbone the tutorial uses. */
    external fun setBoneSegments(id: Int, bone: Int, segments: Int)
    /** Bendy curve profile (ease and scale at the head/tail of the bone). */
    external fun setBoneBendy(
        id: Int, bone: Int, easeIn: Float, easeOut: Float,
        scaleInX: Float, scaleInY: Float, scaleOutX: Float, scaleOutY: Float
    )
    /** This bone's angle follows another bone's angle change scaled/delayed. */
    external fun setBoneAngleControl(
        id: Int, bone: Int, parent: Int, scale: Float, delay: Int
    )
    /** Which Vitruvian set a bone belongs to. */
    external fun setBoneSet(id: Int, bone: Int, set: Int)
    /** Nests a bone under another without moving it; -1 makes it a root. */
    external fun setBoneParent(id: Int, bone: Int, parent: Int)
    /** CCD solves the chain ending at this bone towards its target; returns keyed bones. */
    external fun solveIK(id: Int, bone: Int, chainLength: Int, frame: Int): Int
    /** Bakes a damped spring over the bone angle; returns the baked frame count. */
    external fun bakeBoneDynamics(id: Int, bone: Int, stiffness: Float, dampingPercent: Int): Int
    /** Same, for one channel: 0 angle, 1 x, 2 y, 3 scale. */
    external fun bakeBoneDynamicsChannel(
        id: Int, bone: Int, channel: Int, stiffness: Float, dampingPercent: Int
    ): Int
    /** Drives an action from this bone's angle (smart bone); -1 turns it off. */
    external fun setBoneSmartAction(id: Int, bone: Int, action: Int)
    /** Blender-style Action constraint: driver channel over [rangeMin,rangeMax]
     *  plays the action over [frameStart,frameEnd]. Several can stack. */
    external fun addBoneActionConstraint(
        id: Int, bone: Int, action: Int, channel: Int,
        rangeMin: Float, rangeMax: Float, frameStart: Int, frameEnd: Int, influence: Float
    )
    external fun removeBoneActionConstraint(id: Int, bone: Int, index: Int): Int
    external fun boneActionConstraintCount(id: Int, bone: Int): Int
    external fun boneActionConstraintInfo(id: Int, bone: Int, index: Int): String
    /** The bone's angle keys inside an action; 0 means it cannot drive it. */
    external fun actionBoneKeyCount(action: Int, layerId: Int, boneIndex: Int): Int
    /** Bone channels: 0 angle, 1 x offset, 2 y offset. */
    external fun setBoneChannelKey(id: Int, bone: Int, channel: Int, frame: Int, value: Float)
    external fun boneChannelValue(id: Int, bone: Int, channel: Int, frame: Int): Float
    external fun setBoneBaseValue(id: Int, bone: Int, channel: Int, value: Float)
    external fun boneChannelHasKeys(id: Int, bone: Int, channel: Int): Boolean
    external fun removeBoneKeysAt(id: Int, bone: Int, frame: Int)
    /** "bone,channel,frame,easing" for every bone key on a layer. */
    external fun boneKeyString(id: Int): String
    external fun setBoneKeyInterp(id: Int, bone: Int, channel: Int, frame: Int, interp: Int)
    external fun removeBoneChannelKey(id: Int, bone: Int, channel: Int, frame: Int)

    // Animatable layer channels. A channel without keys is static.
    const val CH_TX = 0
    const val CH_TY = 1
    const val CH_SCALE = 2
    const val CH_ROT = 3
    const val CH_SHEAR = 4
    const val CH_OPACITY = 5
    const val CH_VISIBLE = 6
    const val CH_ORIGIN_X = 7
    const val CH_ORIGIN_Y = 8
    const val CH_Z = 9
    const val CH_COUNT = 10
    /** Pseudo channel for a switch layer's active child; same key API. */
    const val CH_SWITCH = 10
    /** Pseudo channel: active Vitruvian bone set (alternative rigs). */
    const val CH_BONE_SET = 11
    /** Non-uniform squash channels (turn-around tool): key scaleX 1 -> 0.15
     *  while sliding a layer/bone to turn a front view smoothly to profile. */
    const val CH_SCALE_X = 12
    const val CH_SCALE_Y = 13

    external fun setLayerChannelKey(id: Int, channel: Int, frame: Int, value: Float)
    external fun removeLayerChannelKey(id: Int, channel: Int, frame: Int)
    /** Key easing: 0 smooth, 1 linear, 2 hold. */
    external fun setLayerKeyInterp(id: Int, channel: Int, frame: Int, interp: Int)
    external fun removeLayerKeysAt(id: Int, frame: Int)
    /** Moves every key of a layer (channels, bones, points) by delta frames. */
    external fun shiftLayerKeys(id: Int, delta: Int)
    /** Moves only the keys on one frame (timeline key retiming). */
    external fun shiftLayerKeysAt(id: Int, from: Int, delta: Int)
    external fun clearLayerKeys(id: Int)
    external fun layerChannelHasKeys(id: Int, channel: Int): Boolean
    external fun layerChannelValue(id: Int, channel: Int, frame: Int): Float
    external fun layerBaseValue(id: Int, channel: Int): Float
    external fun setLayerBaseValue(id: Int, channel: Int, value: Float)
    /** "channel,frame;..." for every key on the layer. */
    external fun layerKeyString(id: Int): String
}
