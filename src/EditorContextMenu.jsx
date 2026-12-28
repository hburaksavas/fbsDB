import {FilteredMenuItems} from './FilteredMenuItems.jsx';
import {useEffect,useLayoutEffect,useRef,useState} from 'react';
import {createPortal} from 'react-dom';
import {placePopup} from './popupPosition.js';
import {notifyFeedback} from './Feedback';
import {restoreFocus} from './focusManagement';
export function EditorContextMenu({context,actions,onAction,onClose}){
 const root=useRef(null),close=useRef(onClose),[theme,setTheme]=useState(document.documentElement.dataset.theme||'default');close.current=onClose;
 useLayoutEffect(()=>{placePopup(root.current,context);root.current.querySelector('button:not(:disabled)')?.focus()},[context]);
 useEffect(()=>{const changed=()=>setTheme(document.documentElement.dataset.theme||'default'),observer=new MutationObserver(changed);observer.observe(document.documentElement,{attributes:true,attributeFilter:['data-theme']});const pointer=e=>{if(!root.current.contains(e.target))close.current()};const key=e=>{if(e.key==='Escape'||e.key==='Tab'){e.preventDefault();e.stopImmediatePropagation();close.current();return}if(['ArrowDown','ArrowUp','Home','End'].includes(e.key)){e.preventDefault();const buttons=[...root.current.querySelectorAll('button:not(:disabled)')],at=buttons.indexOf(document.activeElement);buttons[e.key==='Home'?0:e.key==='End'?buttons.length-1:(at+(e.key==='ArrowDown'?1:buttons.length-1))%buttons.length]?.focus()}};document.addEventListener('pointerdown',pointer,true);window.addEventListener('keydown',key,true);const node=root.current;return()=>{observer.disconnect();document.removeEventListener('pointerdown',pointer,true);window.removeEventListener('keydown',key,true);restoreFocus(context.trigger,node)}},[context]);
 return createPortal(<div ref={root} className="connection-context-menu editor-context-menu theme-scope" data-theme={theme} role="menu" aria-label="SQL editor actions"><FilteredMenuItems>{actions.map(action=>action.separator?<hr key={action.id}/>:<button type="button" role="menuitem" key={action.id} disabled={action.disabled} onClick={async()=>{onClose();try{await onAction(action.id,context)}catch(error){notifyFeedback({kind:'error',title:'Editor action failed',message:error.message,scope:context.tabId})}}}>{action.label}</button>)}</FilteredMenuItems></div>,document.body);
}
