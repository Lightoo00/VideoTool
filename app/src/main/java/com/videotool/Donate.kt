package com.videotool

/**
 * Donation methods shown in Settings > Support.
 * EDIT THIS LIST: replace the placeholder values with your own links / numbers.
 *  - isLink = true  -> tapping opens the URL in the browser
 *  - isLink = false -> tapping copies the value (e.g. a phone / card number) to the clipboard
 * Delete any method you don't use; if the list is empty the card is hidden.
 */
object Donate {
    data class Method(val icon: String, val title: String, val value: String, val isLink: Boolean)

    val methods: List<Method> = listOf(
        // Qi Card number; hidden in the app until the user taps Donate.
        Method("💳", "Qi Card (كي كارد)", "5213 7209 9223 1279", false),
    )
}
