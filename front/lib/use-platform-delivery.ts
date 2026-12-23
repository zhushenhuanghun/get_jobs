import { useEffect, useRef, useState } from 'react'
import { API_BASE } from './api'

export function usePlatformDelivery(
  platform: 'liepin' | '51job' | 'zhilian',
  setLogin: (value: boolean) => void,
  setCheckingLogin: (value: boolean) => void
) {
  const base = `${API_BASE}/api/${platform}`
  const [isDelivering, setRunning] = useState(false)
  const [progress, setProgress] = useState('')
  const [error, setError] = useState('')
  const pending = useRef(false)
  const revision = useRef(0)

  useEffect(() => {
    let active = true
    let timer: ReturnType<typeof setTimeout>
    const refresh = async () => {
      const version = revision.current
      try {
        const response = await fetch(`${base}/status`, { cache: 'no-store' })
        if (!response.ok) throw new Error()
        const data = await response.json()
        if (!active || pending.current || version !== revision.current) return
        setLogin(Boolean(data.isLoggedIn))
        setCheckingLogin(false)
        setRunning(Boolean(data.isRunning))
        setProgress(data.lastProgress?.message || (data.isRunning ? '正在投递…' : '尚未启动'))
      } catch {
        if (active && !pending.current) setProgress('暂时无法获取任务状态，请检查后端连接')
      } finally {
        if (active) timer = setTimeout(refresh, 2500)
      }
    }
    refresh()
    return () => { active = false; clearTimeout(timer) }
  }, [base, setLogin, setCheckingLogin])

  const run = async (action: 'start' | 'stop', config?: { keywords: string }) => {
    if (pending.current) return
    setError('')
    if (action === 'start' && (!config || config.keywords === '[]')) {
      setError('请先填写搜索关键词')
      return
    }
    pending.current = true
    revision.current++
    try {
      if (config) {
        setProgress('正在保存投递配置…')
        const saved = await fetch(`${base}/config`, {
          method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(config),
        })
        if (!saved.ok) throw new Error('配置保存失败，未启动投递')
      }
      const response = await fetch(`${base}/${action}`, { method: 'POST' })
      const data = await response.json()
      if (!response.ok || !data.success) throw new Error(data.message || '操作失败，请检查登录状态')
      setRunning(true)
      setProgress(action === 'start' ? '已提交任务，正在等待执行…' : '正在停止投递…')
    } catch (e) {
      setProgress('')
      setError(e instanceof Error ? e.message : '无法连接服务')
    } finally {
      pending.current = false
      revision.current++
    }
  }

  return { isDelivering, deliveryMessage: error || progress, start: (config: { keywords: string }) => run('start', config), handleStopDelivery: () => run('stop') }
}
