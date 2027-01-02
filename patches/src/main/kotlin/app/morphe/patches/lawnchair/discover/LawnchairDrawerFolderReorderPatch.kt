package app.morphe.patches.lawnchair.discover

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.removeInstruction
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val FOLDER_TYPE = "Lcom/android/launcher3/folder/Folder;"
private const val FOLDER_INFO_TYPE = "Lcom/android/launcher3/model/data/FolderInfo;"
private const val FOLDER_ICON_TYPE = "Lcom/android/launcher3/folder/FolderIcon;"
private const val DRAG_OBJECT_TYPE = "Lcom/android/launcher3/DropTarget\$DragObject;"
private const val DRAG_OPTIONS_TYPE = "Lcom/android/launcher3/dragndrop/DragOptions;"
private const val DRAG_SOURCE_TYPE = "Lcom/android/launcher3/DragSource;"
private const val WORKSPACE_ITEM_FACTORY_TYPE = "Lcom/android/launcher3/model/data/WorkspaceItemFactory;"
private const val STATE_MANAGER_GO_TO_STATE_SIG =
    "Lcom/android/launcher3/statemanager/StateManager;->goToState(Lcom/android/launcher3/statemanager/BaseState;J)V"

private const val REORDER_HELPER_TYPE = "Lapp/morphe/extension/lawnchair/DrawerFolderReorderHelper;"
private const val ON_BEFORE_DRAG_START_SIG =
    "$REORDER_HELPER_TYPE->onBeforeDragStart(Ljava/lang/Object;$FOLDER_INFO_TYPE" + "Ljava/lang/Object;)Z"
private const val IS_ACTIVE_DRAG_FOLDER_SIG =
    "$REORDER_HELPER_TYPE->isActiveDragFolder(Ljava/lang/Object;)Z"
private const val IS_ACTIVE_INTERNAL_DRAG_SIG =
    "$REORDER_HELPER_TYPE->isActiveInternalDrag(Ljava/lang/Object;Ljava/lang/Object;)Z"
private const val ON_AFTER_DROP_COMPLETED_SIG =
    "$REORDER_HELPER_TYPE->onAfterDropCompleted(Ljava/lang/Object;$FOLDER_INFO_TYPE" + "Landroid/view/View;Z)V"
private const val ON_DRAG_END_SIG =
    "$REORDER_HELPER_TYPE->onDragEnd(Ljava/lang/Object;$FOLDER_INFO_TYPE)V"

/**
 * Enables native drag-and-drop icon reordering inside Lawnchair 16 custom app drawer folders.
 *
 * Workspace folders, auto-categorized drawer folders (id == -1), single-app drawer folders,
 * and external drops into app drawer folders (#7127) retain stock behavior.
 *
 * Dragging an icon out of a drawer folder to the home screen (or cancelling the drag) restores
 * the original in-memory folder contents so the app stays in the drawer folder. Dropping inside
 * the same folder persists the new item ranks to Room's live `FolderItems` table and triggers
 * `InvalidationTracker.refreshVersionsAsync()`.
 */
@Suppress("unused")
val lawnchairDrawerFolderReorderPatch = patch(
    name = "Reorder icons in drawer folders",
    description = "Enables dragging and dropping icons to rearrange apps inside Lawnchair 16 custom app drawer folders, saving the new order to the database live.",
    default = false,
) {
    compatibleWith(
        Compatibility(packageName = "app.lawnchair", name = "Lawnchair"),
        Compatibility(packageName = "app.lawnchair.nightly", name = "Lawnchair Nightly"),
        Compatibility(packageName = "app.lawnchair.play", name = "Lawnchair"),
        Compatibility(packageName = "app.lawnchair.debug", name = "Lawnchair Debug"),
    )

    extendWith("extensions/lawnchair.mpe")

    execute {
        ensureLawnchairRoomBridge()

        val folderClass = mutableClassDefBy(FOLDER_TYPE)
        val folderIconClass = classDefByOrNull(FOLDER_ICON_TYPE)
            ?: throw PatchException("Could not find $FOLDER_ICON_TYPE")

        val mInfoField = folderClass.instanceFields.firstOrNull { it.type == FOLDER_INFO_TYPE }
            ?: throw PatchException("Could not find Folder.mInfo field")
        val mFolderIconField = folderClass.instanceFields.firstOrNull { it.type == FOLDER_ICON_TYPE }
            ?: throw PatchException("Could not find Folder.mFolderIcon field")

        val onDragStart = folderClass.requireMethod(
            name = "onDragStart",
            params = listOf(DRAG_OBJECT_TYPE, DRAG_OPTIONS_TYPE),
            returnType = "V",
        )
        val onDragEnd = folderClass.requireMethod(
            name = "onDragEnd",
            params = emptyList(),
            returnType = "V",
        )
        val isDropEnabled = folderClass.requireMethod(
            name = "isDropEnabled",
            params = emptyList(),
            returnType = "Z",
        )
        val acceptDrop = folderClass.requireMethod(
            name = "acceptDrop",
            params = listOf(DRAG_OBJECT_TYPE),
            returnType = "Z",
        )
        val onDrop = folderClass.requireMethod(
            name = "onDrop",
            params = listOf(DRAG_OBJECT_TYPE, DRAG_OPTIONS_TYPE),
            returnType = "V",
        )
        val onDropCompleted = folderClass.requireMethod(
            name = "onDropCompleted",
            params = listOf("Landroid/view/View;", DRAG_OBJECT_TYPE, "Z"),
            returnType = "V",
        )

        val dragSourceField = onDragStart.instructions.firstNotNullOfOrNull { insn ->
            if (insn.opcode != Opcode.IGET_OBJECT) return@firstNotNullOfOrNull null
            val ref = (insn as? ReferenceInstruction)?.reference as? FieldReference ?: return@firstNotNullOfOrNull null
            if (ref.definingClass == DRAG_OBJECT_TYPE && ref.type == DRAG_SOURCE_TYPE) ref else null
        } ?: throw PatchException("Could not find DragObject.dragSource field in Folder.onDragStart()")

        val mStateField = isDropEnabled.instructions.firstNotNullOfOrNull { insn ->
            if (insn.opcode != Opcode.IGET) return@firstNotNullOfOrNull null
            val ref = (insn as? ReferenceInstruction)?.reference as? FieldReference ?: return@firstNotNullOfOrNull null
            if (ref.definingClass == FOLDER_TYPE && ref.type == "I") ref else null
        } ?: throw PatchException("Could not find Folder.mState field in Folder.isDropEnabled()")

        val isInAppDrawerMethod = findIsInAppDrawerMethod(folderClass, mInfoField)

        val closeMethod = findCloseMethod(onDragStart)
            ?: throw PatchException("Could not find Folder.close(boolean) call in Folder.onDragStart()")
        val completeDragExitMethod = findCompleteDragExitMethod(folderClass, onDragEnd)
        val onItemsChangedMethod = findFolderIconOnItemsChanged(folderClass, folderIconClass, mFolderIconField)

        // Wire helper bridge stubs before mutating Folder methods.
        wireReorderHelperBridges(
            closeMethod = closeMethod,
            mFolderIconField = mFolderIconField,
            onItemsChangedMethod = onItemsChangedMethod,
        )

        // 1. Folder.onDragStart(): allow internal reorder drag for custom drawer folders.
        patchInAppDrawerCheck(
            method = onDragStart,
            mInfoField = mInfoField,
            isInAppDrawerMethod = isInAppDrawerMethod,
            guardLabel = "morphe_keep_drag_start",
        ) {
            """
                iget-object t0, p0, $mInfoField
                iget-object t1, p1, $dragSourceField
                invoke-static {p0, t0, t1}, $ON_BEFORE_DRAG_START_SIG
                move-result t0
            """.trimIndent()
        }

        // 2. Folder.isDropEnabled(): allow drop checks during an active internal drawer drag.
        isDropEnabled.addInstructions(
            0,
            """
                invoke-static {p0}, $IS_ACTIVE_DRAG_FOLDER_SIG
                move-result t0
                if-eqz t0, :morphe_stock_drop_enabled
                iget t0, p0, $mStateField
                const/4 t1, 0x1
                if-eq t0, t1, :morphe_drop_disabled
                const/4 t0, 0x1
                return t0
                :morphe_drop_disabled
                const/4 t0, 0x0
                return t0
                :morphe_stock_drop_enabled
                nop
            """.trimIndent(),
        )

        // 3. Folder.acceptDrop(): accept only drags originating from this same drawer folder.
        patchInAppDrawerCheck(
            method = acceptDrop,
            mInfoField = mInfoField,
            isInAppDrawerMethod = isInAppDrawerMethod,
            guardLabel = "morphe_keep_accept_drop",
        ) {
            """
                iget-object t0, p1, $dragSourceField
                invoke-static {p0, t0}, $IS_ACTIVE_INTERNAL_DRAG_SIG
                move-result t0
            """.trimIndent()
        }

        // 4. Folder.completeDragExit(): let dragging past the folder edge close the drawer folder.
        if (completeDragExitMethod != null) {
            patchInAppDrawerCheck(
                method = completeDragExitMethod,
                mInfoField = mInfoField,
                isInAppDrawerMethod = isInAppDrawerMethod,
                guardLabel = "morphe_keep_drag_exit",
            ) {
                """
                    invoke-static {p0}, $IS_ACTIVE_DRAG_FOLDER_SIG
                    move-result t0
                """.trimIndent()
            }
        }

        // 5. Folder.onDrop(): keep AppInfo as AppInfo and stay in ALL_APPS on internal drawer drops.
        patchOnDrop(onDrop)

        // 6. Folder.onDropCompleted(): persist new order or restore original items on exit/cancel.
        val dropReturnIndices = onDropCompleted.instructions.withIndex()
            .filter { it.value.opcode == Opcode.RETURN_VOID }
            .map { it.index }
            .sortedDescending()
        if (dropReturnIndices.isEmpty()) {
            throw PatchException("Missing return-void in Folder.onDropCompleted()")
        }
        for (idx in dropReturnIndices) {
            onDropCompleted.addInstructions(
                idx,
                """
                    iget-object t0, p0, $mInfoField
                    invoke-static {p0, t0, p1, p3}, $ON_AFTER_DROP_COMPLETED_SIG
                """.trimIndent(),
            )
        }

        // 7. Folder.onDragEnd(): defensive cleanup if a drag ends without onDropCompleted().
        val endReturnIndices = onDragEnd.instructions.withIndex()
            .filter { it.value.opcode == Opcode.RETURN_VOID }
            .map { it.index }
            .sortedDescending()
        if (endReturnIndices.isEmpty()) {
            throw PatchException("Missing return-void in Folder.onDragEnd()")
        }
        for (idx in endReturnIndices) {
            onDragEnd.addInstructions(
                idx,
                """
                    iget-object t0, p0, $mInfoField
                    invoke-static {p0, t0}, $ON_DRAG_END_SIG
                """.trimIndent(),
            )
        }
    }
}

private fun patchInAppDrawerCheck(
    method: MutableMethod,
    mInfoField: FieldReference,
    isInAppDrawerMethod: MethodReference?,
    guardLabel: String,
    conditionSmali: () -> String,
) {
    val insns = method.instructions

    // Case A: un-inlined call to Folder.isInAppDrawer()Z followed by move-result vR.
    if (isInAppDrawerMethod != null) {
        val targetSig = isInAppDrawerMethod.toString()
        val callIdx = insns.indexOfFirst { it.invokeRefOrNull() == targetSig }
        if (callIdx >= 0 && callIdx + 1 < insns.size && insns[callIdx + 1].opcode == Opcode.MOVE_RESULT) {
            val resultReg = (insns[callIdx + 1] as? OneRegisterInstruction)?.registerA
                ?: throw PatchException("Unexpected move-result format in ${method.definingClass}.${method.name}")
            if (resultReg > 15) {
                throw PatchException("Unexpected high register v$resultReg in ${method.definingClass}.${method.name}")
            }
            method.addInstructions(
                callIdx + 2,
                """
                    if-eqz v$resultReg, :$guardLabel
                    ${conditionSmali()}
                    if-eqz t0, :$guardLabel
                    const/4 v$resultReg, 0x0
                    :$guardLabel
                    nop
                """.trimIndent(),
            )
            return
        }
    }

    // Case B: R8-inlined `mInfo.container == -1` check.
    val mInfoFieldSig = mInfoField.toString()
    for (idx in insns.indices) {
        val insn = insns[idx]
        if (insn.opcode != Opcode.IGET_OBJECT) continue
        val ref = (insn as? ReferenceInstruction)?.reference as? FieldReference ?: continue
        if (ref.toString() != mInfoFieldSig) continue

        val nextIdx = idx + 1
        if (nextIdx >= insns.size) continue
        val next = insns[nextIdx]
        if (next.opcode != Opcode.IGET) continue
        val nextRef = (next as? ReferenceInstruction)?.reference as? FieldReference ?: continue
        if (nextRef.name != "container" || nextRef.type != "I") continue

        val containerReg = (next as? TwoRegisterInstruction)?.registerA
            ?: throw PatchException("Unexpected container iget format in ${method.definingClass}.${method.name}")
        if (containerReg > 15) {
            throw PatchException("Unexpected high container register v$containerReg in ${method.definingClass}.${method.name}")
        }
        method.addInstructions(
            nextIdx + 1,
            """
                const/4 t0, -0x1
                if-ne v$containerReg, t0, :$guardLabel
                ${conditionSmali()}
                if-eqz t0, :$guardLabel
                const/4 v$containerReg, 0x0
                :$guardLabel
                nop
            """.trimIndent(),
        )
        return
    }

    throw PatchException("Could not find isInAppDrawer() or mInfo.container check in ${method.definingClass}.${method.name}")
}

private fun patchOnDrop(onDrop: MutableMethod) {
    val insns = onDrop.instructions

    val goToStateIdx = insns.indexOfFirst { it.invokeRefOrNull() == STATE_MANAGER_GO_TO_STATE_SIG }
    val wifIdx = insns.indexOfFirst {
        it.opcode == Opcode.INSTANCE_OF &&
            ((it as? ReferenceInstruction)?.reference?.toString() == WORKSPACE_ITEM_FACTORY_TYPE)
    }

    if (goToStateIdx < 0) {
        throw PatchException("Could not find StateManager.goToState(BaseState, long) in Folder.onDrop()")
    }
    if (wifIdx < 0) {
        throw PatchException("Could not find WorkspaceItemFactory instance-of check in Folder.onDrop()")
    }

    // Apply edits from highest index to lowest so earlier indices remain valid.
    val edits = buildList {
        add(goToStateIdx to "goToState")
        add(wifIdx to "wif")
    }.sortedByDescending { it.first }

    for ((idx, kind) in edits) {
        when (kind) {
            "goToState" -> {
                val invokeInsn = onDrop.instructions[idx]
                val regs = extractInvokeRegs(invokeInsn)
                if (regs.size != 4) {
                    throw PatchException("Unexpected goToState register count: ${regs.size}")
                }
                val invokeSmali = if (invokeInsn.opcode == Opcode.INVOKE_VIRTUAL_RANGE) {
                    "invoke-virtual/range {v${regs.first()} .. v${regs.last()}}, $STATE_MANAGER_GO_TO_STATE_SIG"
                } else {
                    "invoke-virtual {${regs.joinToString(", ") { "v$it" }}}, $STATE_MANAGER_GO_TO_STATE_SIG"
                }
                onDrop.addInstructions(
                    idx,
                    """
                        invoke-static {p0}, $IS_ACTIVE_DRAG_FOLDER_SIG
                        move-result t0
                        if-nez t0, :morphe_skip_go_normal
                        $invokeSmali
                        :morphe_skip_go_normal
                        nop
                    """.trimIndent(),
                )
                onDrop.removeInstruction(idx + 5)
            }
            "wif" -> {
                val resultReg = (onDrop.instructions[idx] as? TwoRegisterInstruction)?.registerA
                    ?: throw PatchException("Unexpected WorkspaceItemFactory instance-of format in Folder.onDrop()")
                if (resultReg > 15) {
                    throw PatchException("Unexpected high register v$resultReg in Folder.onDrop()")
                }
                onDrop.addInstructions(
                    idx + 1,
                    """
                        if-eqz v$resultReg, :morphe_keep_wif
                        invoke-static {p0}, $IS_ACTIVE_DRAG_FOLDER_SIG
                        move-result t0
                        if-eqz t0, :morphe_keep_wif
                        const/4 v$resultReg, 0x0
                        :morphe_keep_wif
                        nop
                    """.trimIndent(),
                )
            }
        }
    }
}

private fun wireReorderHelperBridges(
    closeMethod: MethodReference,
    mFolderIconField: FieldReference,
    onItemsChangedMethod: MethodReference?,
) {
    val helperClass = mutableClassDefBy(REORDER_HELPER_TYPE)

    val closeStub = helperClass.methods.firstOrNull {
        it.name == "closeFolder" && it.parameterTypes == listOf("Ljava/lang/Object;") && it.returnType == "V"
    } ?: throw PatchException("Missing closeFolder(Object) on $REORDER_HELPER_TYPE")

    replaceMethodBody(
        helperClass,
        closeStub,
        registerCount = 2,
        smali = """
            check-cast p0, $FOLDER_TYPE
            const/4 v0, 0x0
            invoke-virtual {p0, v0}, $closeMethod
            return-void
        """.trimIndent(),
    )

    if (onItemsChangedMethod != null) {
        val notifyStub = helperClass.methods.firstOrNull {
            it.name == "notifyFolderIconChanged" &&
                it.parameterTypes == listOf("Ljava/lang/Object;") &&
                it.returnType == "V"
        } ?: throw PatchException("Missing notifyFolderIconChanged(Object) on $REORDER_HELPER_TYPE")

        replaceMethodBody(
            helperClass,
            notifyStub,
            registerCount = 3,
            smali = """
                check-cast p0, $FOLDER_TYPE
                iget-object v0, p0, $mFolderIconField
                if-eqz v0, :done
                const/4 v1, 0x0
                invoke-virtual {v0, v1}, $onItemsChangedMethod
                :done
                return-void
            """.trimIndent(),
        )
    }
}

private fun findIsInAppDrawerMethod(
    folderClass: ClassDef,
    mInfoField: FieldReference,
): MethodReference? = folderClass.methods.firstOrNull { m ->
    if (m.parameterTypes.isNotEmpty() || m.returnType != "Z") return@firstOrNull false
    val insns = m.implementation?.instructions?.toList() ?: return@firstOrNull false
    if (insns.size > 10) return@firstOrNull false
    val mInfoSig = mInfoField.toString()
    val readsMInfo = insns.any {
        it.opcode == Opcode.IGET_OBJECT &&
            ((it as? ReferenceInstruction)?.reference as? FieldReference)?.toString() == mInfoSig
    }
    val readsContainer = insns.any {
        it.opcode == Opcode.IGET &&
            ((it as? ReferenceInstruction)?.reference as? FieldReference)?.let { f ->
                f.name == "container" && f.type == "I"
            } == true
    }
    val hasMinusOne = insns.any {
        it.opcode == Opcode.CONST_4 && (it as? NarrowLiteralInstruction)?.narrowLiteral == -1
    }
    readsMInfo && readsContainer && hasMinusOne
}

private fun findCloseMethod(onDragStart: Method): MethodReference? {
    val insns = onDragStart.implementation?.instructions ?: return null
    return insns.firstNotNullOfOrNull { insn ->
        if (insn.opcode != Opcode.INVOKE_VIRTUAL && insn.opcode != Opcode.INVOKE_VIRTUAL_RANGE) {
            return@firstNotNullOfOrNull null
        }
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: return@firstNotNullOfOrNull null
        if (ref.parameterTypes == listOf("Z") &&
            ref.returnType == "V" &&
            (ref.definingClass == FOLDER_TYPE || ref.definingClass == "Lcom/android/launcher3/AbstractFloatingView;")
        ) {
            ref
        } else {
            null
        }
    }
}

private fun findCompleteDragExitMethod(
    folderClass: ClassDef,
    onDragEnd: Method,
): MutableMethod? {
    val insns = onDragEnd.implementation?.instructions ?: return null
    val callRef = insns.firstNotNullOfOrNull { insn ->
        if (insn.opcode != Opcode.INVOKE_VIRTUAL && insn.opcode != Opcode.INVOKE_VIRTUAL_RANGE) {
            return@firstNotNullOfOrNull null
        }
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: return@firstNotNullOfOrNull null
        if (ref.definingClass == FOLDER_TYPE && ref.parameterTypes.isEmpty() && ref.returnType == "V") {
            ref
        } else {
            null
        }
    } ?: return null

    return (folderClass as? app.morphe.patcher.util.proxy.mutableTypes.MutableClass)?.methods?.firstOrNull {
        it.name == callRef.name && it.parameterTypes.isEmpty() && it.returnType == "V"
    }
}

private fun findFolderIconOnItemsChanged(
    folderClass: ClassDef,
    folderIconClass: ClassDef,
    mFolderIconField: FieldReference,
): MethodReference? {
    folderIconClass.methods.firstOrNull {
        it.name == "onItemsChanged" && it.parameterTypes == listOf("Z") && it.returnType == "V"
    }?.let { return it }

    // Fallback for R8-renamed method: look for the FolderIcon.(Z)V call inside Folder methods
    // that touch mFolderIcon (e.g. addFolderContent / removeFolderContent).
    val iconFieldSig = mFolderIconField.toString()
    for (m in folderClass.methods) {
        val insns = m.implementation?.instructions?.toList() ?: continue
        val usesIcon = insns.any {
            it.opcode == Opcode.IGET_OBJECT &&
                ((it as? ReferenceInstruction)?.reference as? FieldReference)?.toString() == iconFieldSig
        }
        if (!usesIcon) continue
        val candidates = insns.mapNotNull { insn ->
            if (insn.opcode != Opcode.INVOKE_VIRTUAL && insn.opcode != Opcode.INVOKE_VIRTUAL_RANGE) {
                return@mapNotNull null
            }
            val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: return@mapNotNull null
            if (ref.definingClass == FOLDER_ICON_TYPE &&
                ref.parameterTypes == listOf("Z") &&
                ref.returnType == "V"
            ) {
                ref
            } else {
                null
            }
        }
        if (candidates.size == 1 && m.parameterTypes.isNotEmpty()) {
            return candidates.single()
        }
    }
    return null
}

private fun app.morphe.patcher.util.proxy.mutableTypes.MutableClass.requireMethod(
    name: String,
    params: List<String>,
    returnType: String,
): MutableMethod = methods.firstOrNull {
    it.name == name &&
        it.parameterTypes.map { p -> p.toString() } == params &&
        it.returnType == returnType
} ?: throw PatchException("Could not find $name(${params.joinToString("")})$returnType on $type")
