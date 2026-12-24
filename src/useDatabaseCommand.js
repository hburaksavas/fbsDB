import {useCallback,useEffect,useRef} from 'react';
import {sendNativeCommand,subscribeNativeMessages} from './nativeBridge';

// Promise calls for the database tools. The host reads through a second session per tab; every tab used here is asked to close
// its session when the dialog goes away.
export function useDatabaseCommand() {
  const pending=useRef(new Map()),used=useRef(new Set());
  useEffect(()=>{
    const waiting=pending.current,tabs=used.current;
    const unsubscribe=subscribeNativeMessages(message=>{
      const request=waiting.get(message.requestId);if(!request)return;
      if(message.type==='db.progress'){request.onProgress?.(message);return}
      if(message.type!=='db.result'&&message.type!=='host.error')return;
      waiting.delete(message.requestId);
      if(message.type==='host.error')request.reject(Error(message.message||'The database tool failed.'));
      else if(message.error)request.reject(Object.assign(Error(message.error),{cancelled:Boolean(message.cancelled)}));
      else request.resolve(message);
    });
    return()=>{unsubscribe();waiting.clear();for(const tabId of tabs){sendNativeCommand('db.cancel',{tabId});sendNativeCommand('db.close',{tabId})}tabs.clear()};
  },[]);
  const call=useCallback((tabId,command,payload={},onProgress)=>new Promise((resolve,reject)=>{
    used.current.add(tabId);const id=sendNativeCommand(command,{...payload,tabId});
    if(!id){reject(Error('The database tools need the desktop app.'));return}
    pending.current.set(id,{resolve,reject,onProgress});
  }),[]);
  const cancel=useCallback(tabId=>sendNativeCommand('db.cancel',{tabId}),[]);
  return {call,cancel};
}
