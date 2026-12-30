package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.danielealbano.androidremotecontrolmcp.data.model.ToolPermissionsConfig
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.services.accessibility.McpAccessibilityService
import com.danielealbano.androidremotecontrolmcp.services.admin.McpDeviceAdminReceiver
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * MCP tool handler for `admin_lock_screen`.
 *
 * Locks the device immediately using [DevicePolicyManager.lockNow]. Works independently of the
 * accessibility service once Device Admin is enabled in Android Settings.
 */
class AdminLockScreenHandler(
    private val context: Context,
) {
    @Suppress("UnusedParameter")
    fun execute(arguments: JsonObject?): CallToolResult {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(context, McpDeviceAdminReceiver::class.java)
        if (!dpm.isAdminActive(admin)) {
            throw McpToolException.PermissionDenied(
                "Device Admin is not enabled. Enable it in Android Settings > Security > Device admin apps.",
            )
        }
        dpm.lockNow()
        return McpToolUtils.textResult("Screen locked via Device Admin")
    }

    fun register(
        registrar: LoggedToolRegistrar,
        toolNamePrefix: String,
    ) {
        registrar.addTool(
            toolName = TOOL_NAME,
            name = "$toolNamePrefix$TOOL_NAME",
            description =
                "Locks the screen immediately via Device Admin (DevicePolicyManager.lockNow). " +
                    "Works even if the accessibility service is disabled.",
            inputSchema =
                ToolSchema(
                    properties = buildJsonObject {},
                    required = emptyList(),
                ),
        ) { request -> execute(request.arguments) }
    }

    companion object {
        const val TOOL_NAME = "admin_lock_screen"
    }
}

/**
 * MCP tool handler for `get_system_setting`.
 *
 * Reads a setting value from Android `Settings.System`, `Settings.Secure`, or `Settings.Global`.
 */
class GetSystemSettingHandler(
    private val context: Context,
) {
    fun execute(arguments: JsonObject?): CallToolResult {
        val namespace = requireNamespace(arguments)
        val key = requireKey(arguments)
        val resolver = context.contentResolver
        val value =
            when (namespace) {
                NAMESPACE_SYSTEM -> Settings.System.getString(resolver, key)
                NAMESPACE_SECURE -> Settings.Secure.getString(resolver, key)
                NAMESPACE_GLOBAL -> Settings.Global.getString(resolver, key)
                else -> error("Unreachable namespace: $namespace")
            }
        val payload =
            buildJsonObject {
                put("namespace", namespace)
                put("key", key)
                if (value != null) {
                    put("value", value)
                } else {
                    put("value", JsonPrimitive(null as String?))
                }
            }
        return McpToolUtils.textResult(payload.toString())
    }

    fun register(
        registrar: LoggedToolRegistrar,
        toolNamePrefix: String,
    ) {
        registrar.addTool(
            toolName = TOOL_NAME,
            name = "$toolNamePrefix$TOOL_NAME",
            description =
                "Reads an Android setting value from the system, secure, or global namespace " +
                    "(e.g. system/accelerometer_rotation, system/screen_brightness, global/zen_mode).",
            inputSchema =
                ToolSchema(
                    properties =
                        buildJsonObject {
                            putNamespaceSchema()
                            putKeySchema()
                        },
                    required = listOf("namespace", "key"),
                ),
        ) { request -> execute(request.arguments) }
    }

    companion object {
        const val TOOL_NAME = "get_system_setting"
    }
}

/**
 * MCP tool handler for `set_system_setting`.
 *
 * Writes a setting value to Android `Settings.System`, `Settings.Secure`, or `Settings.Global`.
 * Requires `WRITE_SECURE_SETTINGS` (granted once via ADB / Wireless Debugging; survives reboots)
 * for `secure` and `global` namespaces, and `WRITE_SETTINGS` or `WRITE_SECURE_SETTINGS` for `system`.
 */
class SetSystemSettingHandler(
    private val context: Context,
) {
    fun execute(arguments: JsonObject?): CallToolResult {
        val namespace = requireNamespace(arguments)
        val key = requireKey(arguments)
        val value =
            arguments
                ?.get("value")
                ?.jsonPrimitive
                ?.takeIf { it.isString }
                ?.content
                ?: throw McpToolException.InvalidParams("value: required string")

        val hasSecure =
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) ==
                PackageManager.PERMISSION_GRANTED
        if (!hasSecure) {
            throw McpToolException.PermissionDenied(
                "WRITE_SECURE_SETTINGS is not granted. Run once via ADB: " +
                    "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS",
            )
        }

        val resolver = context.contentResolver
        writeSetting(resolver, namespace, key, value)

        return McpToolUtils.textResult(
            buildJsonObject {
                put("namespace", namespace)
                put("key", key)
                put("value", value)
                put("status", "updated")
            }.toString(),
        )
    }

    private fun writeSetting(
        resolver: android.content.ContentResolver,
        namespace: String,
        key: String,
        value: String,
    ) {
        val ok =
            try {
                when (namespace) {
                    NAMESPACE_SYSTEM -> Settings.System.putString(resolver, key, value)
                    NAMESPACE_SECURE -> Settings.Secure.putString(resolver, key, value)
                    NAMESPACE_GLOBAL -> Settings.Global.putString(resolver, key, value)
                    else -> error("Unreachable namespace: $namespace")
                }
            } catch (e: SecurityException) {
                throw McpToolException.PermissionDenied(
                    "Android refused writing $namespace/$key: ${e.message}",
                    cause = e,
                )
            }

        if (!ok) {
            throw McpToolException.ActionFailed("Failed to write setting $namespace/$key")
        }
    }

    fun register(
        registrar: LoggedToolRegistrar,
        toolNamePrefix: String,
    ) {
        registrar.addTool(
            toolName = TOOL_NAME,
            name = "$toolNamePrefix$TOOL_NAME",
            description =
                "Writes an Android setting value in the system, secure, or global namespace " +
                    "(e.g. system/accelerometer_rotation='0' to disable auto-rotate). " +
                    "Requires one-time adb shell pm grant WRITE_SECURE_SETTINGS (survives reboots).",
            inputSchema =
                ToolSchema(
                    properties =
                        buildJsonObject {
                            putNamespaceSchema()
                            putKeySchema()
                            putJsonObject("value") {
                                put("type", "string")
                                put("description", "New string value to store for the setting")
                            }
                        },
                    required = listOf("namespace", "key", "value"),
                ),
        ) { request -> execute(request.arguments) }
    }

    companion object {
        const val TOOL_NAME = "set_system_setting"
    }
}

private const val NAMESPACE_SYSTEM = "system"
private const val NAMESPACE_SECURE = "secure"
private const val NAMESPACE_GLOBAL = "global"
private val VALID_NAMESPACES = setOf(NAMESPACE_SYSTEM, NAMESPACE_SECURE, NAMESPACE_GLOBAL)

private fun requireNamespace(arguments: JsonObject?): String {
    val raw =
        arguments
            ?.get("namespace")
            ?.jsonPrimitive
            ?.takeIf { it.isString }
            ?.content
            ?.lowercase()
            ?: throw McpToolException.InvalidParams("namespace: required string (system, secure, or global)")
    if (raw !in VALID_NAMESPACES) {
        throw McpToolException.InvalidParams("namespace: must be one of system, secure, global")
    }
    return raw
}

private fun requireKey(arguments: JsonObject?): String {
    val raw =
        arguments
            ?.get("key")
            ?.jsonPrimitive
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?: throw McpToolException.InvalidParams("key: required non-empty string")
    if (raw.isEmpty()) {
        throw McpToolException.InvalidParams("key: must not be blank")
    }
    return raw
}

private fun kotlinx.serialization.json.JsonObjectBuilder.putNamespaceSchema() {
    putJsonObject("namespace") {
        put("type", "string")
        put(
            "enum",
            buildJsonArray {
                add(JsonPrimitive(NAMESPACE_SYSTEM))
                add(JsonPrimitive(NAMESPACE_SECURE))
                add(JsonPrimitive(NAMESPACE_GLOBAL))
            },
        )
        put("description", "Android Settings table: system, secure, or global")
    }
}

private fun kotlinx.serialization.json.JsonObjectBuilder.putKeySchema() {
    putJsonObject("key") {
        put("type", "string")
        put("description", "Setting key name (e.g. accelerometer_rotation)")
    }
}

/**
 * MCP tool handler for `set_accessibility_enabled`.
 *
 * Dynamically enables or disables this app's [McpAccessibilityService] in
 * `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` while preserving other enabled services.
 * Requires one-time `WRITE_SECURE_SETTINGS` grant (survives reboots).
 */
class SetAccessibilityEnabledHandler(
    private val context: Context,
) {
    fun execute(arguments: JsonObject?): CallToolResult {
        val enabled =
            arguments
                ?.get("enabled")
                ?.jsonPrimitive
                ?.booleanOrNull
                ?: throw McpToolException.InvalidParams("enabled: required boolean")

        ensureSecureSettingsPermission(context)
        val serviceComponent = ComponentName(context, McpAccessibilityService::class.java).flattenToString()
        val resolver = context.contentResolver
        val existing = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val services =
            existing
                .split(':')
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(serviceComponent, ignoreCase = true) }
                .toMutableList()
        if (enabled) {
            services.add(serviceComponent)
        }
        val joined = services.joinToString(":")
        writeSecureString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, joined)
        writeSecureString(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, if (services.isNotEmpty()) "1" else "0")

        return McpToolUtils.textResult(
            buildJsonObject {
                put("enabled", enabled)
                put("service", serviceComponent)
                put("active_services_count", services.size)
            }.toString(),
        )
    }

    private fun writeSecureString(
        resolver: android.content.ContentResolver,
        key: String,
        value: String,
    ) {
        val ok =
            try {
                Settings.Secure.putString(resolver, key, value)
            } catch (e: SecurityException) {
                throw McpToolException.PermissionDenied(
                    "Android refused writing secure/$key: ${e.message}",
                    cause = e,
                )
            }
        if (!ok) {
            throw McpToolException.ActionFailed("Failed to update secure/$key")
        }
    }

    fun register(
        registrar: LoggedToolRegistrar,
        toolNamePrefix: String,
    ) {
        registrar.addTool(
            toolName = TOOL_NAME,
            name = "$toolNamePrefix$TOOL_NAME",
            description =
                "Dynamically enables or disables this app's Accessibility Service (preserving other enabled services). " +
                    "Requires one-time adb shell pm grant WRITE_SECURE_SETTINGS (survives reboots). " +
                    "Useful to keep Accessibility OFF for banking/UPI apps (e.g. GPay) and toggle ON only when needed.",
            inputSchema =
                ToolSchema(
                    properties =
                        buildJsonObject {
                            putJsonObject("enabled") {
                                put("type", "boolean")
                                put("description", "true to enable Accessibility Service, false to disable it")
                            }
                        },
                    required = listOf("enabled"),
                ),
        ) { request -> execute(request.arguments) }
    }

    companion object {
        const val TOOL_NAME = "set_accessibility_enabled"
    }
}

private fun ensureSecureSettingsPermission(context: Context) {
    val hasSecure =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
    if (!hasSecure) {
        throw McpToolException.PermissionDenied(
            "WRITE_SECURE_SETTINGS is not granted. Run once via ADB: " +
                "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS",
        )
    }
}

/**
 * Registers Device Admin and system settings tools.
 */
fun registerAdminSettingsTools(
    registrar: LoggedToolRegistrar,
    context: Context,
    toolNamePrefix: String,
    perms: ToolPermissionsConfig,
) {
    if (perms.isToolEnabled(AdminLockScreenHandler.TOOL_NAME)) {
        AdminLockScreenHandler(context).register(registrar, toolNamePrefix)
    }
    if (perms.isToolEnabled(GetSystemSettingHandler.TOOL_NAME)) {
        GetSystemSettingHandler(context).register(registrar, toolNamePrefix)
    }
    if (perms.isToolEnabled(SetSystemSettingHandler.TOOL_NAME)) {
        SetSystemSettingHandler(context).register(registrar, toolNamePrefix)
    }
    if (perms.isToolEnabled(SetAccessibilityEnabledHandler.TOOL_NAME)) {
        SetAccessibilityEnabledHandler(context).register(registrar, toolNamePrefix)
    }
}
