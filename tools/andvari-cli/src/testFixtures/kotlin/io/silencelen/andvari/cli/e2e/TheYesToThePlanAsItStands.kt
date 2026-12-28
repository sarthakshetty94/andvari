package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.deletion.AccountDeletion
import io.silencelen.andvari.core.client.deletion.DeletionOutcome
import kotlin.test.assertNotNull

/** The yes to a page that shows the server's plan as it stands now. */
suspend fun AccountDeletion.delete(typedEmail: String, password: CharArray, totp: String?): DeletionOutcome =
    delete(typedEmail, password, totp, named = assertNotNull(preview(), "the server's plan for the deletion"))
