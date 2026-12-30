package app.morphe.patches.lawnchair.discover

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByStrings
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.stringOption
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val MARKET_PREFIX = "market://details?id="
private const val PLAY_STORE_PREFIX = "https://play.google.com/store/apps/details?id="
private const val ACTION_VOICE_COMMAND = "android.intent.action.VOICE_COMMAND"
private const val ACTION_VOICE_ASSIST = "android.intent.action.VOICE_ASSIST"
private const val ACTION_ASSIST = "android.intent.action.ASSIST"
private const val ACTION_AI_ASSIST = "com.samsung.android.intent.action.AI_ASSIST"
private const val ACTION_MAIN = "android.intent.action.MAIN"
private const val CATEGORY_LAUNCHER = "android.intent.category.LAUNCHER"

private const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
private const val GEMINI_APP_PACKAGE = "com.google.android.apps.bard"
private const val SET_PACKAGE_METHOD =
    "Landroid/content/Intent;->setPackage(Ljava/lang/String;)Landroid/content/Intent;"
private const val FLAG_NEW_TASK = 0x10000000

private val micModeOption = stringOption(
    key = "micMode",
    default = "gemini_gateway",
    values = mapOf(
        "Gemini gateway (AI_ASSIST)" to "gemini_gateway",
        "Google Voice Assist (VOICE_ASSIST)" to "voice_assist",
        "Google Assist (ASSIST)" to "assist",
        "Gemini app (com.google.android.apps.bard)" to "gemini_app",
    ),
    title = "Microphone target",
    description = "Intent fired when tapping the Lawnchair dock search bar mic with the Google provider. Defaults to Google App's exported GeminiGatewayActivity (AI_ASSIST). If that doesn't open Gemini on your device, switch to 'Gemini app' or 'Google Voice Assist'.",
    required = true,
)

/**
 * Upstream Lawnchair bug #7444 / #7673: QsbSearchProvider.handleCreateVoiceIntent() sends
 * ACTION_VOICE_COMMAND to com.google.android.googlequicksearchbox, which hits HandsFreeActivity
 * and immediately closes on modern Android with Gemini enabled.
 *
 * This patch intercepts handleCreateVoiceIntent() only when packageName is the stock Google App,
 * leaving all other QSB search providers untouched.
 */
@Suppress("unused")
val lawnchairMicAssistantPatch = patch(
    name = "Fix search bar mic for Gemini",
    description = "Fixes the Lawnchair dock search bar microphone (upstream #7444/#7673) by replacing the broken ACTION_VOICE_COMMAND intent for Google with Gemini or Voice Assist.",
    default = false,
) {
    compatibleWith(
        Compatibility(packageName = "app.lawnchair", name = "Lawnchair"),
        Compatibility(packageName = "app.lawnchair.nightly", name = "Lawnchair Nightly"),
        Compatibility(packageName = "app.lawnchair.play", name = "Lawnchair"),
        Compatibility(packageName = "app.lawnchair.debug", name = "Lawnchair Debug"),
    )

    micModeOption()

    execute {
        val micMode = micModeOption.value!!

        val qsbClassDef = classDefByStrings(MARKET_PREFIX).firstOrNull { classDef ->
            classDef.methods.any { it.hasString(MARKET_PREFIX) && it.hasString(PLAY_STORE_PREFIX) } &&
                classDef.methods.any { method ->
                    method.returnType == "Landroid/content/Intent;" &&
                        method.parameterTypes.isEmpty() &&
                        method.hasString(ACTION_VOICE_COMMAND) &&
                        method.hasVirtualMethodRef(SET_PACKAGE_METHOD)
                }
        } ?: throw PatchException("Could not find Lawnchair QsbSearchProvider.handleCreateVoiceIntent()")

        val qsbClass = mutableClassDefBy(qsbClassDef)
        val voiceMethod = qsbClass.methods.firstOrNull { m ->
            m.returnType == "Landroid/content/Intent;" &&
                m.parameterTypes.isEmpty() &&
                m.instructions.any { it.stringOrNull() == ACTION_VOICE_COMMAND } &&
                m.instructions.any { it.virtualMethodRefOrNull() == SET_PACKAGE_METHOD }
        } ?: throw PatchException("Could not locate handleCreateVoiceIntent() in ${qsbClassDef.type}")

        val insns = voiceMethod.instructions
        val pkgGetIdx = insns.indexOfFirst { insn ->
            insn.opcode == Opcode.IGET_OBJECT &&
                ((insn as? ReferenceInstruction)?.reference as? FieldReference)?.type == "Ljava/lang/String;"
        }
        if (pkgGetIdx < 0) {
            throw PatchException("Could not find packageName field in ${qsbClassDef.type}.${voiceMethod.name}")
        }
        val pkgField = (insns[pkgGetIdx] as ReferenceInstruction).reference as FieldReference

        val smaliBlock = if (micMode == "gemini_app") {
            """
                iget-object t0, p0, ${pkgField.definingClass}->${pkgField.name}:${pkgField.type}
                const-string t1, "$GOOGLE_APP_PACKAGE"
                invoke-virtual {t1, t0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result t0
                if-eqz t0, :skip_mic_gemini_fix
                new-instance t0, Landroid/content/Intent;
                const-string t1, "$ACTION_MAIN"
                invoke-direct {t0, t1}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V
                const-string t1, "$CATEGORY_LAUNCHER"
                invoke-virtual {t0, t1}, Landroid/content/Intent;->addCategory(Ljava/lang/String;)Landroid/content/Intent;
                const-string t1, "$GEMINI_APP_PACKAGE"
                invoke-virtual {t0, t1}, Landroid/content/Intent;->setPackage(Ljava/lang/String;)Landroid/content/Intent;
                const t1, 0x${FLAG_NEW_TASK.toString(16)}
                invoke-virtual {t0, t1}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;
                return-object t0
                :skip_mic_gemini_fix
                nop
            """.trimIndent()
        } else {
            val targetAction = when (micMode) {
                "voice_assist" -> ACTION_VOICE_ASSIST
                "assist" -> ACTION_ASSIST
                "gemini_gateway" -> ACTION_AI_ASSIST
                else -> throw PatchException("Unknown micMode option: $micMode")
            }
            """
                iget-object t0, p0, ${pkgField.definingClass}->${pkgField.name}:${pkgField.type}
                const-string t1, "$GOOGLE_APP_PACKAGE"
                invoke-virtual {t1, t0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result t0
                if-eqz t0, :skip_mic_gemini_fix
                new-instance t0, Landroid/content/Intent;
                const-string t1, "$targetAction"
                invoke-direct {t0, t1}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V
                const t1, 0x${FLAG_NEW_TASK.toString(16)}
                invoke-virtual {t0, t1}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;
                const-string t1, "$GOOGLE_APP_PACKAGE"
                invoke-virtual {t0, t1}, Landroid/content/Intent;->setPackage(Ljava/lang/String;)Landroid/content/Intent;
                return-object t0
                :skip_mic_gemini_fix
                nop
            """.trimIndent()
        }

        voiceMethod.addInstructions(0, smaliBlock)
    }
}

private fun com.android.tools.smali.dexlib2.iface.Method.hasString(value: String): Boolean {
    val insns = implementation?.instructions ?: return false
    return insns.any { it.stringOrNull() == value }
}

private fun com.android.tools.smali.dexlib2.iface.Method.hasVirtualMethodRef(value: String): Boolean {
    val insns = implementation?.instructions ?: return false
    return insns.any { it.virtualMethodRefOrNull() == value }
}

private fun com.android.tools.smali.dexlib2.iface.instruction.Instruction.stringOrNull(): String? {
    if (opcode != Opcode.CONST_STRING && opcode != Opcode.CONST_STRING_JUMBO) return null
    return ((this as? ReferenceInstruction)?.reference as? StringReference)?.string
}

private fun com.android.tools.smali.dexlib2.iface.instruction.Instruction.virtualMethodRefOrNull(): String? {
    if (opcode != Opcode.INVOKE_VIRTUAL && opcode != Opcode.INVOKE_VIRTUAL_RANGE) return null
    return ((this as? ReferenceInstruction)?.reference as? MethodReference)?.toString()
}
