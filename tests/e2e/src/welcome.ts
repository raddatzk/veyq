// The welcome tour (uc.account.welcome) comes up unasked after an account's first sign-in, over the page a scenario is
// about to use. Every page of the suite skips it the moment it stands in the way of an action or an awaited assertion, as
// a person in a hurry would; what the tour itself shows is the web's own test's (WelcomeDialog.test.ts).
import type { BrowserContext, Page } from '@playwright/test'

const skipOn = (page: Page) =>
  page.addLocatorHandler(page.getByTestId('welcome-dialog'), async (dialog) => {
    // the tour's Skip, or the last step's own button: an account that knows another platform gets that step alone
    await dialog.getByTestId('welcome-skip').or(dialog.getByTestId('welcome-next')).first().click()
  })

/** Skip the tour on every page [context] has or opens. Call it before the context's first page. */
export async function skipWelcome(context: BrowserContext): Promise<void> {
  // a page closed before the handler is set needs none
  context.on('page', (page) => void skipOn(page).catch(() => undefined))
  for (const page of context.pages()) await skipOn(page)
}
