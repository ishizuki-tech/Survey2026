package com.negi.survey.vm

import android.text.SpannableString
import android.text.Spanned
import android.text.style.TtsSpan

/** Only the approved introduction contact is marked as a telephone number, in either language. */
internal fun introductionPhoneRange(text: String, utteranceId: String): IntRange? {
    if (utteranceId != "Q00" && !utteranceId.contains("|nid=Q00|")) return null
    val contact = "+254 724 740 197"
    val start = text.indexOf(contact)
    return if (start < 0) null else start until start + contact.length
}

/** Keeps display/export text intact; the configured TTS engine chooses localized pronunciation. */
internal fun questionSpeechInput(text: String, utteranceId: String): CharSequence {
    val range = introductionPhoneRange(text, utteranceId) ?: return text
    return SpannableString(text).apply {
        setSpan(
            TtsSpan.TelephoneBuilder().setCountryCode("254").setNumberParts("724 740 197").build(),
            range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }
}
