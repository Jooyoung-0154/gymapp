// 대상: react-dom의 createPortal()
// 웹 안내 툴팁이 사용하는 React 포털의 타입을 선언합니다. 실행 코드는 react-dom에서 제공합니다.
declare module 'react-dom' {
  export function createPortal(children: import('react').ReactNode, container: Element | DocumentFragment, key?: import('react').Key | null): import('react').ReactPortal;
}
