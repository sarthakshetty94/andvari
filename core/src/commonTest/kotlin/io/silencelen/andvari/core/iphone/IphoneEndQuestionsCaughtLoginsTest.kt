package io.silencelen.andvari.core.iphone

/**
 * The logins that autofill caught: every end of an account on this phone deletes them, and so does forgetting its server.
 *
 * The sign-out said them before the other questions did (IphoneSignOutCaughtLoginsTest). Its case here, [signingOut], is
 * new only in its bed: the logins wait in the engine's queue, and the question takes their number from the engine's
 * check. An older build fails this one case because of the bed, not because a line is missing.
 */
class IphoneEndQuestionsCaughtLoginsTest : IphoneEndQuestionsContract(LeftByAutofill.LOGINS)
