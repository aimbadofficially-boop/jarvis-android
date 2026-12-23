package com.jarvis.assistant

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.telecom.TelecomManager

/** Incoming calls: who is calling, and answering or declining. */
object PhoneTools {
    fun nameForNumber(ctx: Context, number: String): String? = try {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

    fun answer(ctx: Context): String = try {
        ctx.getSystemService(TelecomManager::class.java).acceptRingingCall()
        "Answered."
    } catch (e: SecurityException) {
        "I'm not allowed to answer calls yet. Ask the user to tap Permissions and allow phone calls."
    } catch (e: Exception) {
        "Couldn't answer: ${e.message}"
    }

    @Suppress("DEPRECATION")
    fun decline(ctx: Context): String = try {
        if (ctx.getSystemService(TelecomManager::class.java).endCall()) "Declined." else "There was no call to decline."
    } catch (e: SecurityException) {
        "I'm not allowed to end calls yet. Ask the user to tap Permissions and allow phone calls."
    } catch (e: Exception) {
        "Couldn't decline: ${e.message}"
    }
}
