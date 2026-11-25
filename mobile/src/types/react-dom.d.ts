// Only the portal API used by web tooltips; react-dom is already an application dependency.
declare module 'react-dom' {
  export function createPortal(children: import('react').ReactNode, container: Element | DocumentFragment, key?: import('react').Key | null): import('react').ReactPortal;
}
