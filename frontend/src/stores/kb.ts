import { defineStore } from 'pinia'
import { listEnabledKb, type KnowledgeBase } from '@/api/kb'

const KB_KEY = 'cyberrag_x_kb'

/** 全局知识库上下文: Wiki 工作台 / 图谱探索 / Agent 研究共享同一选择 */
export const useKbStore = defineStore('kb', {
  state: () => ({
    kbs: [] as KnowledgeBase[],
    currentId: Number(localStorage.getItem(KB_KEY)) || null as number | null,
    loaded: false,
  }),
  getters: {
    current(state): KnowledgeBase | null {
      return state.kbs.find((k) => k.id === state.currentId) || null
    },
  },
  actions: {
    async load(force = false) {
      if (this.loaded && !force) return
      this.kbs = await listEnabledKb()
      if (this.kbs.length && !this.kbs.some((k) => k.id === this.currentId)) {
        this.setCurrent(this.kbs[0].id)
      }
      if (!this.kbs.length) {
        this.currentId = null
      }
      this.loaded = true
    },
    setCurrent(id: number | null) {
      this.currentId = id
      if (id) localStorage.setItem(KB_KEY, String(id))
      else localStorage.removeItem(KB_KEY)
    },
  },
})
