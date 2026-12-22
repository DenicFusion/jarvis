package com.fx.jarvis

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager

/** Dual SIM support: find the phone's SIMs, and place a call on the one he picks (where the phone allows it). */
object Sims {
    class Sim(val label: String, val handle: PhoneAccountHandle)

    @SuppressLint("MissingPermission")
    fun list(context: Context): List<Sim> {
        if (!People.granted(context, Manifest.permission.READ_PHONE_STATE)) return emptyList()
        return try {
            val telecom = context.getSystemService(TelecomManager::class.java)
            val infos = try {
                context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty()
            } catch (_: Exception) { emptyList() }
            val found = mutableListOf<Triple<Int, String, PhoneAccountHandle>>()
            for ((order, handle) in telecom.callCapablePhoneAccounts.withIndex()) {
                val account = telecom.getPhoneAccount(handle) ?: continue
                if (account.capabilities and PhoneAccount.CAPABILITY_SIM_SUBSCRIPTION == 0) continue
                val info = infos.firstOrNull { it.iccId == handle.id || it.subscriptionId.toString() == handle.id }
                val slot = info?.simSlotIndex ?: order
                val carrier = (info?.carrierName ?: account.label)?.toString().orEmpty().trim()
                found.add(Triple(slot, carrier, handle))
            }
            found.sortedBy { it.first }.mapIndexed { index, t ->
                Sim("SIM ${index + 1}" + if (t.second.isNotEmpty()) ", ${t.second}" else "", t.third)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    fun place(context: Context, number: String, sim: Sim?) {
        val telecom = context.getSystemService(TelecomManager::class.java)
        val extras = Bundle()
        if (sim != null) extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, sim.handle)
        telecom.placeCall(Uri.fromParts("tel", number, null), extras)
    }

    @SuppressLint("MissingPermission")
    fun inCall(context: Context): Boolean? = try {
        if (People.granted(context, Manifest.permission.READ_PHONE_STATE))
            context.getSystemService(TelecomManager::class.java).isInCall else null
    } catch (_: Exception) { null }
}
