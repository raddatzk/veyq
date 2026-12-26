<script setup lang="ts">
// The welcome tour and the web's overview (uc.account.welcome), mounted once by the member's chrome; what is shown, and
// when, is `welcome.ts`'. One step at a time, skippable at every one; closing it in any way counts as seen. A click beside
// it does not close it: it comes up unasked, so a click meant for the page must not lose it.
//
// Core names no application: the list is what each registered about itself (`ApplicationInfo.about`), without those
// switched off here. Groups and links are named only where this instance has them.
import { computed, ref, watch, watchEffect } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import VeyqButton from '../../../shared/ui/VeyqButton.vue'
import VeyqDialog from '../../../shared/ui/VeyqDialog.vue'
import VeyqIcon from '../../../shared/ui/VeyqIcon.vue'
import type { VeyqIconName } from '../../../shared/ui/icons'
import { account } from '../../../app/account'
import { vaultState } from '../../../app/vault'
import { registry } from '../../../core/applications/registry'
import { useCapabilities } from '../../../shared/state/useCapabilities'
import { CORE_GROUP_SPACE, CORE_PUBLIC_SHARES } from '../../platform/capabilities'
import { closeTour, introduce, tour } from './welcome'

type Step = 'about' | 'applications' | 'sharing' | 'kit' | 'overview'
interface Point { icon: VeyqIconName; title: string; text: string }

const { t } = useI18n()
const router = useRouter()
const { hasCapability, isSwitchedOff } = useCapabilities()

watchEffect(() => {
  if (account.userId && vaultState.unlocked) void introduce()
})

const steps = computed<readonly Step[]>(() =>
  tour.value === 'overview' ? ['overview'] : ['about', 'applications', 'sharing', 'kit', 'overview'],
)
const at = ref(0)
watch(tour, () => { at.value = 0 })
const step = computed(() => steps.value[at.value] ?? 'overview')
const last = computed(() => at.value >= steps.value.length - 1)
const visible = computed({ get: () => tour.value !== null, set: (open) => { if (!open) closeTour() } })

const point = (icon: VeyqIconName, key: string): Point => ({ icon, title: t(`welcome.${key}.title`), text: t(`welcome.${key}.text`) })

const applications = computed<Point[]>(() =>
  registry.applications().flatMap((app) => {
    if (!app.about || isSwitchedOff(app.id)) return []
    const kind = registry.kinds().map((k) => registry.kind(k)).find((k) => k.supported && registry.applicationOf(k.kind) === app.id)
    return [{ icon: kind?.supported ? kind.icon : 'file', title: t(app.name), text: t(app.about) }]
  }),
)
const points = computed<Point[]>(() => {
  switch (step.value) {
    case 'applications':
      return applications.value
    case 'sharing':
      return [
        point('user', 'personal'),
        point('users', 'shared'),
        ...(hasCapability(CORE_GROUP_SPACE) ? [point('lock', 'groups')] : []),
        ...(hasCapability(CORE_PUBLIC_SHARES) ? [point('link', 'links')] : []),
      ]
    case 'kit':
      return [point('mobile', 'kitDevice'), point('key', 'kitPassword'), point('shield', 'kitKeep')]
    case 'overview':
      return [point('bars', 'whereSpaces'), point('plus', 'whereNew'), point('search', 'whereSearch'), point('cog', 'whereAccount')]
    default:
      return []
  }
})

function next() {
  if (last.value) closeTour()
  else at.value++
}
function openKit() {
  closeTour()
  void router.push('/settings/security')
}
</script>

<template>
  <VeyqDialog v-model:visible="visible" :header="t(`welcome.${step}.title`)" keep-on-outside class="welcome-dialog" data-testid="welcome-dialog">
    <p class="welcome-intro">{{ t(`welcome.${step}.text`) }}</p>
    <ul v-if="points.length" class="welcome-points">
      <li v-for="p in points" :key="p.title" class="welcome-point">
        <VeyqIcon :name="p.icon" class="welcome-point__icon" />
        <div>
          <strong>{{ p.title }}</strong>
          <span>{{ p.text }}</span>
        </div>
      </li>
    </ul>
    <VeyqButton
      v-if="step === 'kit'"
      type="button"
      :label="t('welcome.openKit')"
      icon="id-card"
      variant="secondary"
      appearance="text"
      size="small"
      data-testid="welcome-kit"
      @click="openKit"
    />
    <p v-if="steps.length > 1" class="welcome-progress" aria-live="polite">{{ t('welcome.progress', { n: at + 1, of: steps.length }) }}</p>
    <div class="veyq-dialog-action-row">
      <VeyqButton v-if="!last" type="button" :label="t('welcome.skip')" variant="secondary" appearance="text" data-testid="welcome-skip" @click="closeTour" />
      <span v-else />
      <div class="welcome-steps">
        <VeyqButton v-if="at > 0" type="button" :label="t('welcome.back')" variant="secondary" appearance="outlined" data-testid="welcome-back" @click="at--" />
        <VeyqButton type="button" :label="last ? t('welcome.start') : t('welcome.next')" data-testid="welcome-next" @click="next" />
      </div>
    </div>
  </VeyqDialog>
</template>

<style scoped>
.welcome-intro {
  margin: 0 0 1.25rem;
}
.welcome-points {
  display: grid;
  gap: 1rem;
  margin: 0 0 1rem;
  padding: 0;
  list-style: none;
}
.welcome-point {
  display: grid;
  grid-template-columns: 1.5rem 1fr;
  gap: 0.75rem;
}
.welcome-point__icon {
  margin-top: 0.15rem;
  color: var(--app-muted);
}
.welcome-point strong,
.welcome-point span {
  display: block;
}
.welcome-point span,
.welcome-progress {
  color: var(--app-muted);
  font-size: 0.9rem;
}
.welcome-progress {
  margin: 0.75rem 0;
}
.welcome-steps {
  display: flex;
  gap: 0.5rem;
}
</style>
