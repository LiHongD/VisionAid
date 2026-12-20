package com.visionaid.assist

import com.visionaid.assist.settings.Contact
import com.visionaid.assist.settings.ContactCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactCodecTest {

    @Test
    fun roundTripKeepsOrderAndFields() {
        val list = listOf(Contact("张三", "13800138000"), Contact("李四", "13900139000"))
        val encoded = ContactCodec.encode(list)
        assertEquals(list, ContactCodec.decode(encoded))
    }

    @Test
    fun decodeNullReturnsNullAndEmptyReturnsEmpty() {
        assertNull(ContactCodec.decode(null))
        assertEquals(emptyList<Contact>(), ContactCodec.decode(""))
    }

    @Test
    fun malformedRecordsAreSkipped() {
        val raw = "张三\u001F13800138000\u001E坏记录\u001E\u001F139\u001E王五\u001F13900139000"
        assertEquals(listOf(Contact("张三", "13800138000"), Contact("王五", "13900139000")), ContactCodec.decode(raw))
    }
}