package app.morphe.patches.lawnchair.discover

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByStrings
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val ACTION_VIEW_STR = "android.intent.action.VIEW"
private const val INTENT_INIT_VIEW =
    "Landroid/content/Intent;-><init>(Ljava/lang/String;Landroid/net/Uri;)V"
private const val EXTRA_SESSION_KEY = "android.support.customtabs.extra.SESSION"

private const val MARKET_PREFIX = "market://details?id="
private const val PLAY_STORE_PREFIX = "https://play.google.com/store/apps/details?id="

private const val ICON_ROW_MEDIUM_STR = "icon_row_medium"
private const val SUGGESTION_STR = "suggestion"
private const val SPACE_STR = "space"

// Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
private const val FLAG_NEW_AND_CLEAR_TASK = 0x10008000
// Intent.FLAG_ACTIVITY_NEW_TASK (drop CLEAR_TASK so Custom Tabs overlay cleanly)
private const val FLAG_NEW_TASK_ONLY = 0x10000000

/**
 * Adds the standard AndroidX Custom Tabs session extra (`android.support.customtabs.extra.SESSION`
 * = null IBinder) to Lawnchair's own web launch intents:
 * 1. `QsbSearchProvider.createWebsiteIntent()` (search bar website fallback / "always open website")
 * 2. Inlined `SearchTargetFactory.createWebSuggestionsTarget()` (App Search web suggestions)
 *
 * Browsers that support Custom Tabs (Chrome, Firefox, Brave, etc.) open these as an overlay tab
 * instead of a full browser tab; browsers without Custom Tabs support fall back normally.
 */
@Suppress("unused")
val lawnchairSearchCustomTabsPatch = patch(
    name = "Open web searches in Custom Tabs",
    description = "Adds the Custom Tabs session extra to Lawnchair's search bar website launches and App Search web suggestions so they open in an in-app Custom Tab instead of a full browser tab.",
    default = false,
) {
    compatibleWith(
        Compatibility(packageName = "app.lawnchair", name = "Lawnchair"),
        Compatibility(packageName = "app.lawnchair.nightly", name = "Lawnchair Nightly"),
        Compatibility(packageName = "app.lawnchair.play", name = "Lawnchair"),
        Compatibility(packageName = "app.lawnchair.debug", name = "Lawnchair Debug"),
    )

    execute {
        // 1. QsbSearchProvider.createWebsiteIntent()
        val qsbClassDef = classDefByStrings(MARKET_PREFIX).firstOrNull { classDef ->
            classDef.methods.any { it.hasString(MARKET_PREFIX) && it.hasString(PLAY_STORE_PREFIX) } &&
                classDef.methods.any { method ->
                    method.returnType == "Landroid/content/Intent;" &&
                        method.parameterTypes.isEmpty() &&
                        method.hasString(ACTION_VIEW_STR) &&
                        method.hasMethodRef(INTENT_INIT_VIEW)
                }
        } ?: throw PatchException("Could not find Lawnchair QsbSearchProvider.createWebsiteIntent()")

        val qsbClass = mutableClassDefBy(qsbClassDef)
        val qsbMethod = qsbClass.methods.firstOrNull { m ->
            m.returnType == "Landroid/content/Intent;" &&
                m.parameterTypes.isEmpty() &&
                m.instructions.any { it.stringOrNull() == ACTION_VIEW_STR } &&
                m.instructions.any { it.methodRefOrNull() == INTENT_INIT_VIEW }
        } ?: throw PatchException("Could not locate createWebsiteIntent() in ${qsbClassDef.type}")

        val qsbInsns = qsbMethod.instructions
        val qsbIntentInitIdx = qsbInsns.indexOfFirst { it.methodRefOrNull() == INTENT_INIT_VIEW }
        if (qsbIntentInitIdx < 0) {
            throw PatchException("Missing Intent.<init>(String, Uri) in ${qsbClassDef.type}.${qsbMethod.name}")
        }
        val qsbIntentReg = (qsbInsns[qsbIntentInitIdx] as? FiveRegisterInstruction)?.registerC
            ?: throw PatchException("Unexpected Intent.<init> format in ${qsbClassDef.type}.${qsbMethod.name}")

        // Drop FLAG_ACTIVITY_CLEAR_TASK before inserting instructions so indices stay exact.
        val flagsIdx = qsbInsns.indexOfFirst { insn ->
            (insn.opcode == Opcode.CONST || insn.opcode == Opcode.CONST_HIGH16) &&
                (insn as? NarrowLiteralInstruction)?.narrowLiteral == FLAG_NEW_AND_CLEAR_TASK
        }
        if (flagsIdx >= 0) {
            val flagsReg = (qsbInsns[flagsIdx] as OneRegisterInstruction).registerA
            qsbMethod.replaceInstruction(flagsIdx, "const v$flagsReg, 0x${FLAG_NEW_TASK_ONLY.toString(16)}")
        }
        qsbMethod.addCustomTabSessionExtra(afterIdx = qsbIntentInitIdx + 1, intentReg = qsbIntentReg)

        // 2. Inlined SearchTargetFactory.createWebSuggestionsTarget()
        val suggestClassDef = classDefByStrings(ICON_ROW_MEDIUM_STR).firstOrNull { classDef ->
            classDef.methods.any { method ->
                method.hasString(ICON_ROW_MEDIUM_STR) &&
                    method.hasString(SUGGESTION_STR) &&
                    method.hasString(SPACE_STR) &&
                    method.hasString(ACTION_VIEW_STR) &&
                    method.hasMethodRef(INTENT_INIT_VIEW)
            }
        } ?: throw PatchException("Could not find Lawnchair web suggestions target builder")

        val suggestClass = mutableClassDefBy(suggestClassDef)
        val suggestMethod = suggestClass.methods.firstOrNull { m ->
            val insns = m.instructions
            insns.any { it.stringOrNull() == ICON_ROW_MEDIUM_STR } &&
                insns.any { it.stringOrNull() == SUGGESTION_STR } &&
                insns.any { it.stringOrNull() == SPACE_STR } &&
                insns.any { it.stringOrNull() == ACTION_VIEW_STR } &&
                insns.any { it.methodRefOrNull() == INTENT_INIT_VIEW }
        } ?: throw PatchException("Could not locate web suggestion builder method in ${suggestClassDef.type}")

        val suggestInsns = suggestMethod.instructions
        val actionViewIdx = suggestInsns.indexOfFirst { it.stringOrNull() == ACTION_VIEW_STR }
        val suggestIntentInitIdx = (actionViewIdx until suggestInsns.size).firstOrNull {
            suggestInsns[it].methodRefOrNull() == INTENT_INIT_VIEW
        } ?: throw PatchException("Missing Intent.<init>(String, Uri) in ${suggestClassDef.type}.${suggestMethod.name}")

        val suggestIntentReg = (suggestInsns[suggestIntentInitIdx] as? FiveRegisterInstruction)?.registerC
            ?: throw PatchException("Unexpected Intent.<init> format in ${suggestClassDef.type}.${suggestMethod.name}")

        suggestMethod.addCustomTabSessionExtra(afterIdx = suggestIntentInitIdx + 1, intentReg = suggestIntentReg)
    }
}

private fun MutableMethod.addCustomTabSessionExtra(afterIdx: Int, intentReg: Int) {
    addInstructions(
        afterIdx,
        """
            new-instance t0, Landroid/os/Bundle;
            invoke-direct {t0}, Landroid/os/Bundle;-><init>()V
            const-string t1, "$EXTRA_SESSION_KEY"
            const/4 t2, 0x0
            invoke-virtual {t0, t1, t2}, Landroid/os/Bundle;->putBinder(Ljava/lang/String;Landroid/os/IBinder;)V
            invoke-virtual {v$intentReg, t0}, Landroid/content/Intent;->putExtras(Landroid/os/Bundle;)Landroid/content/Intent;
        """.trimIndent(),
    )
}

private fun com.android.tools.smali.dexlib2.iface.Method.hasString(value: String): Boolean {
    val insns = implementation?.instructions ?: return false
    return insns.any { it.stringOrNull() == value }
}

private fun com.android.tools.smali.dexlib2.iface.Method.hasMethodRef(value: String): Boolean {
    val insns = implementation?.instructions ?: return false
    return insns.any { it.methodRefOrNull() == value }
}

private fun Instruction.stringOrNull(): String? {
    if (opcode != Opcode.CONST_STRING && opcode != Opcode.CONST_STRING_JUMBO) return null
    return ((this as? ReferenceInstruction)?.reference as? StringReference)?.string
}

private fun Instruction.methodRefOrNull(): String? {
    if (opcode != Opcode.INVOKE_DIRECT && opcode != Opcode.INVOKE_DIRECT_RANGE) return null
    return ((this as? ReferenceInstruction)?.reference as? MethodReference)?.toString()
}
