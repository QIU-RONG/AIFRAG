declare module '*.vue' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<Record<string, any>, Record<string, any>, any>
  export default component
}

declare module 'markdown-it' {
  export interface Token {
    type: string
    tag: string
    info: string
    content: string
    meta: any
    children: Token[] | null
    attrSet(name: string, value: string): void
  }
  export interface StateCore {
    tokens: Token[]
    env: any
    Token: new (type: string, tag: string, nesting: number) => Token
  }
  export default class MarkdownIt {
    constructor(options?: Record<string, unknown>)
    renderer: {
      rules: Record<string, ((tokens: Token[], idx: number, options: any, env: any, self: any) => string) | undefined>
    }
    core: {
      ruler: {
        after(afterName: string, ruleName: string, fn: (state: StateCore) => void): void
      }
    }
    render(src: string, env?: Record<string, unknown>): string
  }
}
