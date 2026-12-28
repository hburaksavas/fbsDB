// The interface scale is a CSS zoom on the root element. Pointer events, getBoundingClientRect and innerWidth/innerHeight
// report screen pixels, while left/top/width in a style are multiplied by that zoom. Every popup goes through this file so
// the conversion happens once. Positions passed in are always screen pixels.
export const interfaceZoom = () => globalThis.document?.documentElement?.currentCSSZoom || 1;

export function unzoomedRect(rect, zoom = interfaceZoom()) {
  return rect && { left: rect.left / zoom, top: rect.top / zoom, right: rect.right / zoom, bottom: rect.bottom / zoom, width: rect.width / zoom, height: rect.height / zoom };
}
export const unzoomedViewport = (zoom = interfaceZoom()) => ({ width: innerWidth / zoom, height: innerHeight / zoom });

// Opens right and down from the point. Without room it opens to the other side of the point (or of the anchor when its
// top is given), and only when neither side fits does it slide along the window edge.
export function popupPoint({ x, y, top = y }, size, viewport, margin = 6) {
  const along = (start, opposite, length, limit) => start + length <= limit - margin ? Math.max(margin, start)
    : opposite - length >= margin && opposite <= limit ? opposite - length
      : Math.max(margin, limit - length - margin);
  return { left: along(x, x, size.width, viewport.width), top: along(y, top, size.height, viewport.height) };
}

// Below or above an anchor: slides along the window edge sideways instead of flipping, so it stays next to its button.
export function anchoredPoint(anchor, size, viewport, { margin = 8, gap = 4 } = {}) {
  const left = Math.max(margin, Math.min(anchor.left, viewport.width - size.width - margin));
  return { left, top: popupPoint({ x: left, y: anchor.bottom + gap, top: anchor.top - gap }, size, viewport, margin).top };
}

function applyPoint(node, point, zoom) {
  node.style.left = `${point.left / zoom}px`;
  node.style.top = `${point.top / zoom}px`;
}
const measure = node => { node.style.left = '0px'; node.style.top = '0px'; return node.getBoundingClientRect(); };
const viewportSize = () => ({ width: innerWidth, height: innerHeight });

export function placePopup(node, point, margin) {
  if (node) applyPoint(node, popupPoint(point, measure(node), viewportSize(), margin), interfaceZoom());
}
export function placeAnchoredPopup(node, anchor, options) {
  if (node) applyPoint(node, anchoredPoint(anchor, measure(node), viewportSize(), options), interfaceZoom());
}

// A tooltip belongs to its control. For a wide or tall area that would be far from the pointer, so there it follows the pointer.
export function tooltipAnchor(rect, pointer, { wide = 240, tall = 72 } = {}) {
  const box = { left: rect.left, right: rect.right, top: rect.top, bottom: rect.bottom };
  if (pointer && rect.width > wide) box.left = box.right = Math.max(rect.left, Math.min(pointer.x, rect.right));
  if (pointer && rect.height > tall) { const y = Math.max(rect.top, Math.min(pointer.y, rect.bottom)); box.top = y - 8; box.bottom = y + 16; }
  return box;
}
export function tooltipPoint(anchor, size, viewport, margin = 8) {
  const left = Math.max(margin, Math.min((anchor.left + anchor.right) / 2 - size.width / 2, viewport.width - size.width - margin));
  const above = anchor.top - size.height - margin, below = anchor.bottom + margin;
  return { left, top: above >= margin ? above : Math.max(margin, Math.min(below, viewport.height - size.height - margin)) };
}
