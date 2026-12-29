import { Clock, Search, Minus, Plus } from 'lucide-react'
import { Input } from '@/shared/ui/input'
import { Button } from '@/shared/ui/button'
import { useLabels } from './common'
import type { ChatTurn } from './api'
import type { Selection } from './timeline'

export function TrajectoryToolbar({
  timed, setTimed, canTime, actualTime, setActualTime, collapsed, setCollapsed, folded, setFolded, turns,
  owners, parents, search, setSearch, setSelected, range, setRange,
}: {
  timed: boolean; setTimed: (v: boolean) => void; canTime: boolean
  actualTime: boolean; setActualTime: (v: boolean) => void
  collapsed: number[]; setCollapsed: (v: number[]) => void
  folded: string[]; setFolded: (v: string[]) => void
  turns: ChatTurn[]; owners: string[]; parents: string[]
  search: string; setSearch: (v: string) => void; setSelected: (id?: string) => void
  range: Selection; setRange: (v: Selection) => void
}) {
  const t = useLabels()
  const allFolded = owners.length > 0 && owners.every(id => folded.includes(id))
  return (
      <div role="toolbar" aria-label={t('trajectory')} className="flex flex-wrap items-center gap-1 px-1.5 py-1 text-muted-foreground">
        <Button
          size="xs"
          variant={timed ? 'secondary' : 'ghost'}
          disabled={!canTime}
          title={!canTime ? t('unrecorded') : undefined}
          aria-pressed={timed}
          onClick={() => setTimed(!timed)}
        >
          <Clock size={12} />{t('length')}
        </Button>
        <Button size="xs" variant={actualTime ? 'secondary' : 'ghost'} aria-pressed={actualTime}
          onClick={() => setActualTime(!actualTime)}>
          <Clock size={12} />{t('actualTime')}
        </Button>
        <Button
          size="xs"
          variant="ghost"
          aria-pressed={!!turns.length && collapsed.length === turns.length}
          onClick={() => setCollapsed(collapsed.length === turns.length ? [] : turns.map(turn => turn.turn))}
        >
          {collapsed.length === turns.length ? <Plus size={12} /> : <Minus size={12} />}
          {t(collapsed.length === turns.length ? 'expand' : 'collapse')}
        </Button>
        <Button size="xs" variant="ghost" disabled={!owners.length} aria-pressed={allFolded}
          onClick={() => setFolded(allFolded ? folded.filter(id => !owners.includes(id)) : [...new Set([...folded, ...owners])])}>
          {allFolded ? <Plus size={12} /> : <Minus size={12} />}
          {t(allFolded ? 'showTools' : 'hideTools')}
        </Button>
        {!!parents.length && <Button size="xs" variant="ghost" aria-pressed={parents.every(id => folded.includes(id))}
          onClick={() => setFolded(parents.every(id => folded.includes(id)) ? folded.filter(id => !parents.includes(id)) : [...new Set([...folded, ...parents])])}>
          {t(parents.every(id => folded.includes(id)) ? 'showSubtools' : 'hideSubtools')}
        </Button>}
        <label className="relative ml-auto w-48 max-w-full">
          <Search size={13} className="absolute left-2 top-1/2 -translate-y-1/2" />
          <Input type="search" className="h-7 bg-muted/40 pl-7 text-xs" value={search}
            placeholder={t('searchRows')} aria-label={t('searchRows')}
            onChange={(e) => { setSearch(e.target.value); setCollapsed([]); setFolded([]); setSelected(undefined) }} />
        </label>
        {range && (
          <Button variant="outline" size="xs" onClick={() => setRange(null)}>
            {t('clear')}
          </Button>
        )}
      </div>
  )
}
