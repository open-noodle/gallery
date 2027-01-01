<script lang="ts">
  type Props = {
    title: string;
    text: string;
  };

  const { title, text }: Props = $props();
</script>

<div class="flex flex-col gap-1.5">
  <!-- takes the focus when the button that led here is gone -->
  <h1 tabindex="-1" class="text-[26px]/8 font-semibold text-balance outline-none">{title}</h1>
  <p class="max-w-[760px] text-[15px]/[23px] text-pretty text-muted">{text}</p>
</div>
