# Back on a zoomed photo (native Android app)

## Problem

Back on a zoomed photo does not close the viewer. It brings the bars back, and the photo stays zoomed. Only a second Back closes the viewer.

## Cause

Back was meant to go step by step: zoom, details, viewer. But the step for the zoom only sets the viewer's own `zoomed` to false. The zoom
itself belongs to the page and stays.

## Behaviour

- **Given** a zoomed photo, **when** Back is pressed, **then** the viewer closes, and the photo flies from its zoomed place into its tile,
  or fades out where there is no tile to fly to.
- **Given** a zoomed photo, **when** a back gesture pulls, **then** the photo goes with it. Let go, the viewer closes. Taken back, the photo is
  as large as before. It can have moved a little: the first moves of the finger still pan it, before the system takes them for a back gesture.
- **Given** open details, **when** Back is pressed, **then** they close first, now also when the photo above them is zoomed.

## Design

The step for the zoom goes, and `BackLayer.Zoom` with it, as nothing else uses it. What is left is the way Back closes a photo that is not
zoomed. Its flight starts where the photo is drawn, so also from a zoomed place.

The other way was to repair the step, so that the first Back zooms out. Google Photos, the Immich app and the Flutter app (whose `PopScope` does
not ask for the zoom) close at once, and there are two ways to zoom out already: a double tap and two fingers.

A second Back during the short flight goes to what is beneath, as it already did for a photo that is not zoomed. That is left as it is.

## iOS

No change. There the swipe from the edge, the back button and Escape go step by step (`BackStep`), and the step for the zoom does zoom out. So
the two apps differ here on purpose: on Android, Back leads to where one came from.

## Tests

On the JVM: `BackZoomedTest` for Back, for the flight, for the gesture taken back, and for open details. All four fail without the change.
`BackOrderTest` has the new order.

## Version pairings

Client-only: no server call, field or saved state changes.
