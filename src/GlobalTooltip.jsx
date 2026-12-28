import { createPortal } from "react-dom";
import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { interfaceZoom, tooltipAnchor, tooltipPoint } from "./popupPosition.js";

const tooltipId = "fbsdb-app-tooltip";
const editorSelector = ".monaco-editor, .editor-container";
const findControlSelector = '.find-widget [role="button"][aria-label], .find-widget [role="checkbox"][aria-label]';
const eligible = element => !element.closest(editorSelector) || element.matches(findControlSelector);

function tooltipText(element) {
  return element.getAttribute("data-tooltip-content")?.trim()
    || element.getAttribute("title")?.trim()
    || (element.matches("button[aria-label], [role='button'][aria-label], [role='checkbox'][aria-label]") ? element.getAttribute("aria-label")?.trim() : "")
    || "";
}

// Removing a title (below) is itself an attribute change; without this the observer would re-run and fall back to the aria-label,
// replacing a descriptive title with a short label.
const ownTitleRemovals = new WeakSet();

function prepareTooltip(element) {
  if (!(element instanceof Element) || !eligible(element)) return;
  const text = tooltipText(element);
  if (!text) return;
  element.dataset.appTooltip = text;
  if (element.hasAttribute("title")) { ownTitleRemovals.add(element); element.removeAttribute("title"); }
}

export function GlobalTooltip() {
  const [tooltip, setTooltip] = useState(null);
  const timer = useRef(null);
  const activeElement = useRef(null);
  const tooltipElement = useRef(null);
  const pointer = useRef(null);

  useEffect(() => {
    const removeDescription = (element) => {
      if (!element) return;
      const ids = (element.getAttribute("aria-describedby") || "").split(/\s+/).filter(Boolean).filter(id => id !== tooltipId);
      if (ids.length) element.setAttribute("aria-describedby", ids.join(" "));
      else element.removeAttribute("aria-describedby");
    };
    const hide = () => {
      clearTimeout(timer.current);
      removeDescription(activeElement.current);
      activeElement.current = null;
      setTooltip(null);
    };
    const place = (element, text) => {
      if (!element?.isConnected || !eligible(element)) return;
      const ids = new Set((element.getAttribute("aria-describedby") || "").split(/\s+/).filter(Boolean));
      ids.add(tooltipId);
      element.setAttribute("aria-describedby", [...ids].join(" "));
      activeElement.current = element;
      const shell = document.querySelector(".desktop-shell");
      setTooltip({ text, theme: shell?.dataset.theme || "default", accent: getComputedStyle(shell || document.documentElement).getPropertyValue("--accent").trim() });
    };
    const schedule = (element, delay = 420) => {
      prepareTooltip(element);
      const text = element?.dataset.appTooltip;
      if (!text || !eligible(element)) return;
      clearTimeout(timer.current);
      if (activeElement.current !== element) removeDescription(activeElement.current);
      timer.current = setTimeout(() => place(element, text), delay);
    };
    const closestTarget = (target) => target instanceof Element ? target.closest(`[data-app-tooltip], ${findControlSelector}`) : null;
    // Monaco's managed toolbar hover can overlap its own target. Handle only
    // Find/Replace controls here; editor documentation hovers remain interactive.
    const suppressFindHover = event => {
      if (event.target instanceof Element && event.target.closest(findControlSelector)) event.stopPropagation();
    };
    const onPointerOver = event => {
      const element = closestTarget(event.target);
      if (element && !element.contains(event.relatedTarget)) { pointer.current = { x: event.clientX, y: event.clientY }; schedule(element); }
    };
    const onPointerMove = event => { if (pointer.current) pointer.current = { x: event.clientX, y: event.clientY }; };
    const onPointerOut = event => {
      const element = closestTarget(event.target);
      if (element && !element.contains(event.relatedTarget)) hide();
    };
    const onFocusIn = event => {
      const element = closestTarget(event.target);
      // Menus and dialogs move the focus themselves after a click; a tooltip there would appear away from the pointer.
      if (element?.matches(":focus-visible")) { pointer.current = null; schedule(element, 350); }
    };
    const onFocusOut = event => {
      if (closestTarget(event.target)) hide();
    };
    const prepareTree = root => {
      if (root instanceof Element) prepareTooltip(root);
      root.querySelectorAll?.("[data-tooltip-content], [title], button[aria-label], [role='button'][aria-label], [role='checkbox'][aria-label]").forEach(prepareTooltip);
    };
    prepareTree(document.body);
    const observer = new MutationObserver(records => {
      for (const record of records) {
        if (record.type === "attributes") {
          if (record.attributeName === "title" && !record.target.hasAttribute("title") && ownTitleRemovals.delete(record.target)) continue;
          prepareTooltip(record.target);
        }
        else record.addedNodes.forEach(node => prepareTree(node));
      }
      // A removed control sends no pointerout, so its tooltip would stay on screen.
      if (activeElement.current && !activeElement.current.isConnected) hide();
    });
    observer.observe(document.body, { subtree: true, childList: true, attributes: true, attributeFilter: ["title", "aria-label", "data-tooltip-content"] });
    const themeObserver=new MutationObserver(()=>{const shell=document.querySelector('.desktop-shell');setTooltip(current=>current?{...current,theme:shell?.dataset.theme||'default',accent:getComputedStyle(shell||document.documentElement).getPropertyValue('--accent').trim()}:current)});
    const shell=document.querySelector('.desktop-shell');if(shell)themeObserver.observe(shell,{attributes:true,attributeFilter:['data-theme']});
    document.addEventListener("pointerover", onPointerOver, true);
    document.addEventListener("pointermove", onPointerMove, true);
    document.addEventListener("mouseover", suppressFindHover, true);
    document.addEventListener("pointerout", onPointerOut, true);
    document.addEventListener("focusin", onFocusIn, true);
    document.addEventListener("focusout", onFocusOut, true);
    document.addEventListener("pointerdown", hide, true);
    document.addEventListener("scroll", hide, true);
    window.addEventListener("resize", hide);
    return () => {
      observer.disconnect();themeObserver.disconnect();
      clearTimeout(timer.current);
      removeDescription(activeElement.current);
      document.removeEventListener("pointerover", onPointerOver, true);
      document.removeEventListener("pointermove", onPointerMove, true);
      document.removeEventListener("mouseover", suppressFindHover, true);
      document.removeEventListener("pointerout", onPointerOut, true);
      document.removeEventListener("focusin", onFocusIn, true);
      document.removeEventListener("focusout", onFocusOut, true);
      document.removeEventListener("pointerdown", hide, true);
      document.removeEventListener("scroll", hide, true);
      window.removeEventListener("resize", hide);
    };
  }, []);

  useLayoutEffect(() => {
    const node = tooltipElement.current;
    if (!tooltip || !node || !activeElement.current) return;
    const zoom = interfaceZoom(), viewport = { width: innerWidth, height: innerHeight };
    node.style.left = "0px"; node.style.top = "0px";
    node.style.maxWidth = `${Math.min(320, viewport.width / zoom - 16)}px`;
    node.style.maxHeight = `${Math.min(320, viewport.height / zoom - 16)}px`;
    const point = tooltipPoint(tooltipAnchor(activeElement.current.getBoundingClientRect(), pointer.current), node.getBoundingClientRect(), viewport);
    node.style.left = `${point.left / zoom}px`; node.style.top = `${point.top / zoom}px`;
  }, [tooltip]);

  if (!tooltip) return null;
  return createPortal(<div ref={tooltipElement} id={tooltipId} className={`app-tooltip theme-scope theme-${tooltip.theme}`} data-theme={tooltip.theme} role="tooltip" style={{ "--accent": tooltip.accent }}>{tooltip.text}</div>, document.body);
}
