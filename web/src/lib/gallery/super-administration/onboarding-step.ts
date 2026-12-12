import OnboardingSuperAdministration from '#lib/gallery/super-administration/OnboardingSuperAdministration.svelte';
import { OnboardingRole } from '#lib/types.ts';
import { mdiShieldAccountOutline } from '@mdi/js';

export type GalleryOnboardingComponent = typeof OnboardingSuperAdministration;

/**
The first administrator's optional step about super-administration, spread into upstream's onboarding steps. A server
step, so it runs once, during the server's own onboarding: nobody can hold the role yet.
*/
export const galleryOnboardingSteps = (title: string) => [
  {
    name: 'super_administration',
    component: OnboardingSuperAdministration,
    role: OnboardingRole.SERVER,
    title,
    icon: mdiShieldAccountOutline,
  },
];
