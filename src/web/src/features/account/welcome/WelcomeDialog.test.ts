// @vitest-environment happy-dom
// The welcome tour and the web's overview (uc.account.welcome): the whole tour for an account nobody welcomed, the
// overview alone for one that knows veyq from another platform, nothing once both were seen - and nothing, unmarked,
// while the register does not answer. How the register keeps it is deviceRegister.test.ts's.
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'

const push = vi.hoisted(() => vi.fn())
vi.mock('vue-router', () => ({ useRouter: () => ({ push }) }))
vi.mock('../deviceRegister', () => ({ readIntroduced: vi.fn(), markIntroduced: vi.fn() }))

import WelcomeDialog from './WelcomeDialog.vue'
import { openTour, tour } from './welcome'
import { markIntroduced, readIntroduced } from '../deviceRegister'
import { account } from '../../../app/account'
import { clearVault, setUnlocked } from '../../../app/vault'
import { capabilityState } from '../../../shared/state/capabilities'
import { registry } from '../../../core/applications/registry'
import { realI18n, t } from '../../../test/i18n'

registry.registerApplication({ id: 'on', name: 'common.email', about: 'common.password' })
registry.registerApplication({ id: 'off', name: 'common.zoom', about: 'common.undo' })

let user = 0
let w: VueWrapper | null = null
const unlock = () => setUnlocked(new Uint8Array(32), { kemSeed: new Uint8Array(32), sign: new Uint8Array(32) }, 'cold')
const seen = (...what: string[]) => vi.mocked(readIntroduced).mockResolvedValue(new Set(what))
async function start() {
  w?.unmount()
  w = mount(WelcomeDialog, { global: { plugins: [realI18n()] }, attachTo: document.body })
  await flushPromises()
}
const title = () => document.querySelector('.veyq-dialog__title')?.textContent ?? null
const text = () => document.querySelector('[data-testid="welcome-dialog"]')?.textContent ?? ''
async function click(id: string) {
  document.querySelector<HTMLElement>(`[data-testid="${id}"]`)!.click()
  await flushPromises()
}

beforeEach(() => {
  vi.clearAllMocks()
  localStorage.clear()
  tour.value = null
  account.userId = `welcome-user-${++user}`
  capabilityState.ids = ['on', 'core.group-space', 'core.public-shares']
  vi.mocked(markIntroduced).mockResolvedValue()
  unlock()
})
afterEach(() => {
  w?.unmount()
  w = null
  clearVault()
  capabilityState.ids = null
})

describe('WelcomeDialog', () => {
  it('walks an account nobody welcomed through all five steps, then marks both and never returns here', async () => {
    seen()
    await start()
    const titles = [title()]
    for (let i = 0; i < 4; i++) {
      await click('welcome-next')
      titles.push(title())
    }
    expect(titles).toEqual(['about', 'applications', 'sharing', 'kit', 'overview'].map((s) => t(`welcome.${s}.title`)))
    expect(markIntroduced).not.toHaveBeenCalled()
    await click('welcome-next')
    expect(title()).toBeNull()
    expect(markIntroduced).toHaveBeenCalledExactlyOnceWith(['welcome', 'web'])
    vi.mocked(readIntroduced).mockClear()
    await start()
    expect(title()).toBeNull()
    expect(readIntroduced, 'this browser knows: nothing is asked').not.toHaveBeenCalled()
  })

  it('shows the overview alone to an account welcomed on another platform', async () => {
    seen('welcome', 'ios')
    await start()
    expect(title()).toBe(t('welcome.overview.title'))
    expect(document.querySelector('[data-testid="welcome-skip"]')).toBeNull()
    await click('welcome-next')
    expect(markIntroduced).toHaveBeenCalledOnce()
  })

  it('shows nothing once both were seen on another device', async () => {
    seen('welcome', 'web')
    await start()
    expect(readIntroduced).toHaveBeenCalledOnce()
    expect(title()).toBeNull()
  })

  it('a register that does not answer introduces nothing and marks nothing: the next start asks again', async () => {
    vi.mocked(readIntroduced).mockRejectedValueOnce(new Error('offline'))
    await start()
    expect(title()).toBeNull()
    expect(markIntroduced).not.toHaveBeenCalled()
    seen()
    await start()
    expect(title()).toBe(t('welcome.about.title'))
  })

  it('waits for the unlock', async () => {
    clearVault()
    seen()
    await start()
    expect(readIntroduced).not.toHaveBeenCalled()
    unlock()
    await flushPromises()
    expect(title()).toBe(t('welcome.about.title'))
  })

  it('skipping counts as seen, a failed write included', async () => {
    seen()
    vi.mocked(markIntroduced).mockRejectedValue(new Error('offline'))
    await start()
    await click('welcome-skip')
    expect(title()).toBeNull()
    await start()
    expect(title()).toBeNull()
  })

  it('names the applications switched on here, and groups and links only where the instance has them', async () => {
    seen()
    await start()
    await click('welcome-next')
    expect(text()).toContain(t('common.password'))
    expect(text()).not.toContain(t('common.undo'))
    await click('welcome-next')
    expect(text()).toContain(t('welcome.groups.title'))
    expect(text()).toContain(t('welcome.links.text'))
    capabilityState.ids = ['on']
    await flushPromises()
    expect(text()).not.toContain(t('welcome.groups.title'))
    expect(text()).not.toContain(t('welcome.links.text'))
  })

  it('leads from the Emergency Kit step to the security settings', async () => {
    seen()
    await start()
    for (let i = 0; i < 3; i++) await click('welcome-next')
    await click('welcome-kit')
    expect(push).toHaveBeenCalledWith('/settings/security')
    expect(title()).toBeNull()
  })

  it('the account menu opens the whole tour again, and closing it writes nothing more', async () => {
    seen('welcome', 'web')
    await start()
    openTour()
    await flushPromises()
    expect(title()).toBe(t('welcome.about.title'))
    await click('welcome-skip')
    expect(markIntroduced).not.toHaveBeenCalled()
  })
})
