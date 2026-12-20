package com.visionaid.assist.settings

/**
 * 联系人列表的纯文本编解码（纯 Kotlin，可单测，无需 JSON 依赖）：
 * 编码格式：name\u001Fphone\u001Ename\u001Fphone
 */
object ContactCodec {
    private const val FIELD_SEP = '\u001F'
    private const val RECORD_SEP = '\u001E'

    fun encode(list: List<Contact>): String =
        list.joinToString(RECORD_SEP.toString()) { "${it.name}$FIELD_SEP${it.phone}" }

    fun decode(raw: String?): List<Contact>? {
        if (raw == null) return null
        if (raw.isEmpty()) return emptyList()
        return raw.split(RECORD_SEP).mapNotNull { rec ->
            val parts = rec.split(FIELD_SEP)
            if (parts.size >= 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) Contact(parts[0], parts[1]) else null
        }
    }
}