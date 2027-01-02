# Years, Months and All on the Web

The buttons above your photos switch the web timeline between **Years**, **Months** and **All**. They work the same on the Photos page, in albums and Spaces, in search results and in shared links. For the phone apps, see [Using the apps](/features/native-apps/using-the-apps).

Clicking a card or a photo zooms into it. Going back zooms out again, so you can see where you came from.

<video
src={require('./img/web-timeline-zoom.mp4').default}
width="80%"
title="From Years to a month, to one of its photos, and back"
autoPlay
loop
muted
playsInline
controls
/>

## Years

One card per year, with the number of photos, the two places most of them were taken, and a bar for each month. The taller the bar, the more photos that month has.

- Click a card to open **Months** at that year.
- Click a bar to open **Months** at that month.

<img src={require('./img/web-timeline-years.webp').default} width="80%" title="The Years view" />

## Months

One card per month, under a heading with the year. The photos on a card are spread over the whole month, from its first days on the left to its last on the right. The small number on a photo is the day it was taken; hover over the photo to see the weekday.

- Click a photo to open **All** at that photo.
- Click the name of the month to open **All** at that month.

<img src={require('./img/web-timeline-months.webp').default} width="80%" title="The Months view" />

## All

Every photo, day by day.

A text icon in the bottom-left corner of a photo says that it has a description: open the photo and its info panel to read it. Visitors of a shared link see the icon too, unless the link hides metadata. To turn the icons off in your browser, go to [`Account Settings > App Settings`](https://my.immich.app/user-settings?isOpen=app-settings) and turn off **Show description icons on photos**.

## Change the size

In **Years** and **Months** you choose how many cards share a row, in **All** how large the photos are:

- use the **Larger** and **Smaller** buttons, or the slider between them, at the right end of the toolbar;
- hold Ctrl and turn the mouse wheel over the photos;
- pinch on a touchscreen or a trackpad.

Your browser remembers the size, separately for each view. While filters are on, the buttons are hidden in Years and Months, and in All they show only where the toolbar has room. The other two ways always work.

To enlarge the whole page, text included, use Ctrl and + instead of the mouse wheel.

<img src={require('./img/web-timeline-photo-sizes.webp').default} width="100%" title="Small and large photos in All" />

:::note
The largest photo sizes load a sharper version of each photo, which uses more data.
:::

## With filters on

The cards count and show only the photos that match your [filters](/features/dynamic-filter-suggestions).
