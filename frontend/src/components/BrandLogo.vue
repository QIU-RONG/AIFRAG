<script setup lang="ts">
withDefaults(
  defineProps<{
    size?: number
    framed?: boolean
  }>(),
  {
    size: 28,
    framed: false,
  },
)
</script>

<template>
  <span
    class="brand-monogram"
    :class="{ 'is-framed': framed }"
    :style="{ width: `${size}px`, height: `${size}px` }"
    aria-hidden="true"
  >
    <svg
      viewBox="0 0 32 32"
      fill="none"
      :width="framed ? Math.round(size * 0.72) : size"
      :height="framed ? Math.round(size * 0.72) : size"
    >
      <path
        d="M15.8 9.2H11.1L7.8 12.5V19.5L11.1 22.8H15.8"
        stroke="currentColor"
        stroke-width="2.6"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path
        d="M15.4 9.5L19.9 22.5L24.5 9.5"
        stroke="var(--accent)"
        stroke-width="2.6"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </svg>
  </span>
</template>

<style scoped>
.brand-monogram {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--text-primary);
  flex: none;
}

.brand-monogram.is-framed {
  border-radius: 9px;
  background: var(--bg-elevated);
  border: 1px solid var(--border-strong);
  box-shadow: var(--shadow-sm), var(--inner-highlight);
}
</style>
