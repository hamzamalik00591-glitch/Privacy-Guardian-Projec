package com.example.privacyguardian

/** SIMULATED privacy policy for device tests (same text as the unit-test fixture; not any real company's policy). */
object PolicyFixtures {
    val SAMPLE_POLICY = """
        Example Notes Privacy Policy. This privacy policy explains how Example Notes collects and uses personal information.
        We collect your precise location when you choose to tag a note with a place.
        We may read your contacts so that you can share a note with a friend.
        We collect your device identifier and IP address to keep your account secure.
        We share usage data with analytics partners who help us improve the app.
        We do not sell your personal information to anyone.
        We retain notes for as long as your account exists and delete them within 30 days after you close it.
        You have the right to access your data and to request deletion at any time.
        Our app is not directed at children under 13.
        We may send you messages about new features and post updates on social media.
        Data is encrypted in transit and at rest, and we apply further security measures to protect it.
        Some data may be transferred to servers outside your country.
        If you have questions about this policy, contact the privacy team through the support page in the app settings menu.
        This policy may change over time and we will tell you about important changes before they apply to your notes.
    """.trimIndent()
}
