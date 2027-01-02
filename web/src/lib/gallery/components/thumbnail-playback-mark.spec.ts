import Thumbnail from '#lib/components/assets/thumbnail/Thumbnail.svelte';
import { playVideoThumbnailOnHover } from '#lib/stores/preferences.store.ts';
import { factory } from '#test/unit/factories.ts';
import { mdiPlay } from '@mdi/js';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import '../../../app.css';

const mark = () => page.getByTestId('playback-mark');
const playIcon = () =>
  mark()
    .element()
    .querySelector(`path[d="${CSS.escape(mdiPlay)}"]`);
const video = () => document.querySelector('video');

const videoOf = (seconds: number) =>
  factory.timelineAsset({ isVideo: true, isImage: false, duration: seconds * 1000, livePhotoVideoId: null });
const livePhoto = () =>
  factory.timelineAsset({ isVideo: false, isImage: true, duration: null, livePhotoVideoId: 'motion' });

describe('the playback mark of a thumbnail', () => {
  beforeEach(async () => {
    playVideoThumbnailOnHover.set(true);
    await userEvent.unhover(document.body);
  });
  afterEach(() => playVideoThumbnailOnHover.set(true));

  it.each([
    [0.4, '0:01'],
    [7, '0:07'],
    [83, '1:23'],
    [754, '12:34'],
    [3750, '1:02:30'],
  ])('shows and speaks the length of a video of %i seconds', async (seconds, length) => {
    await render(Thumbnail, { asset: videoOf(seconds), thumbnailSize: 235 });
    await expect.element(mark()).toBeVisible();
    await expect.element(mark()).toHaveTextContent(length);
    expect(playIcon()).toBeVisible();
    await expect.element(page.getByRole('link', { name: length })).toBeInTheDocument();
  });

  it('keeps the length and the play mark on a portrait video at the smallest size', async () => {
    await render(Thumbnail, { asset: videoOf(7), thumbnailWidth: 75, thumbnailHeight: 100 });
    await expect.element(mark().getByText('0:07')).toBeVisible();
    expect(playIcon()).toBeVisible();
  });

  it.each([null, 0])('shows only the play mark on a video whose length is %s', async (duration) => {
    await render(Thumbnail, { asset: { ...videoOf(1), duration }, thumbnailWidth: 42, thumbnailHeight: 56 });
    await expect.element(mark()).toBeVisible();
    expect(mark().element().textContent!.trim()).toBe('');
    expect(playIcon()).toBeVisible();
  });

  it('keeps the length where the play mark has no room', async () => {
    await render(Thumbnail, { asset: videoOf(7), thumbnailWidth: 42, thumbnailHeight: 56 });
    await expect.element(mark().getByText('0:07')).toBeVisible();
    expect(playIcon()).not.toBeVisible();
  });

  it.each([42, 60, 75, 85, 100])('leaves the selection check free on a video %i px wide', async (width) => {
    await render(Thumbnail, { asset: videoOf(3750), thumbnailWidth: width, thumbnailHeight: 100, selected: true });
    const check = page.getByRole('checkbox').element().firstElementChild!.getBoundingClientRect();
    const { left, top } = mark().element().getBoundingClientRect();
    expect(left >= check.right || top >= check.bottom).toBe(true);
  });

  it('shows nothing on a Live Photo until it is pointed at', async () => {
    await render(Thumbnail, { asset: livePhoto(), thumbnailSize: 235 });
    await expect.element(mark()).not.toBeVisible();
    await userEvent.hover(page.getByRole('link').first());
    await expect.element(mark()).toBeVisible();
    expect(playIcon()).toBeNull();
    expect(video()?.src).toContain('/motion/');
  });

  it('shows the mark of a Live Photo that has the keyboard focus', async () => {
    await render(Thumbnail, { asset: livePhoto(), thumbnailSize: 235 });
    await userEvent.tab();
    await expect.element(mark()).toBeVisible();
    expect(playIcon()).toBeNull();
  });

  it.each([
    ['video', () => videoOf(12)],
    ['Live Photo', livePhoto],
  ])('plays a %s only while pointing at the mark when play on hover is off', async (_, asset) => {
    playVideoThumbnailOnHover.set(false);
    await render(Thumbnail, { asset: asset(), thumbnailSize: 235 });
    await userEvent.hover(page.getByRole('link').first());
    await expect.element(mark()).toBeVisible();
    expect(video()).toBeNull();
    await userEvent.hover(mark());
    await expect.poll(video).not.toBeNull();
    await userEvent.hover(page.getByRole('link').first());
    await expect.poll(video).toBeNull();
  });
});
