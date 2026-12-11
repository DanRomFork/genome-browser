// Vite's `?raw` imports (file contents as a string), for tests that read a file outside src/.
declare module '*?raw' {
  const text: string
  export default text
}
