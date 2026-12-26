// The introductions a person sees once (uc.account.welcome): the **welcome** - what veyq is, its applications, who sees
// what, the Emergency Kit - once per account, and the **overview** of where things are, once per PLATFORM, this client
// being `web`. A first sign-in shows both as one tour; an account that knows veyq from an app gets the web's overview alone.
//
// **What was seen follows the account**, sealed in its device register (`deviceRegister.ts` § `introduced`): the operator
// learns neither that a person was welcomed nor which platforms they use. A preference of this browser and account
// repeats it, for two reasons: a start that has shown everything asks the server nothing, and a register this device
// cannot write (or an older app that dropped the map) does not bring the tour back here at every start.
//
// **Unknown is not unseen.** A register that cannot be read or is refused introduces nothing: the next start asks again.
import { ref } from 'vue'
import { createScopedPreference } from '../../../shared/state/scopedPreference'
import { markIntroduced, readIntroduced } from '../deviceRegister'

export const WELCOME = 'welcome'
/** This client's platform, as the register names it (the apps': `android`, `ios`, `macos`, `windows`, `linux`). */
export const PLATFORM = 'web'

/** What the dialog shows: the whole tour, this platform's overview alone, or nothing (closed). */
export type Tour = 'full' | 'overview'
export const tour = ref<Tour | null>(null)

export const seenHere = createScopedPreference<'yes' | 'no'>('veyq.introduced', (raw) => (raw === 'yes' ? raw : undefined), 'no')

/** Show what this person has not seen yet. Asked once the vault is open and the account is known. */
export async function introduce(): Promise<void> {
  if (seenHere.value.value === 'yes') return
  let seen: ReadonlySet<string>
  try {
    seen = await readIntroduced()
  } catch {
    return
  }
  if (tour.value !== null) return // opened from the menu meanwhile
  if (!seen.has(WELCOME)) tour.value = 'full'
  else if (!seen.has(PLATFORM)) tour.value = 'overview'
  else seenHere.set('yes')
}

/** The account menu's entry: the whole tour again. */
export function openTour(): void {
  tour.value = 'full'
}

/** The tour was read or skipped - both are an answer, and the account menu keeps it. */
export function closeTour(): void {
  if (tour.value === null) return
  tour.value = null
  if (seenHere.value.value === 'yes') return
  seenHere.set('yes')
  // Either tour ends with both seen: the overview alone is only shown to an account already welcomed. A failed write
  // costs one more showing on another device, never an error here.
  void markIntroduced([WELCOME, PLATFORM]).catch(() => {})
}
