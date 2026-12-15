from pathlib import Path
import sys,json,re,math
from flight import analyze
out=Path(sys.argv[1])
rows={}
def load(root,label):
    path=out/'evidence'/(label+'.json')
    if not path.exists() or path.stat().st_size==0:
        data=analyze(root)
        path.write_text(json.dumps(data,indent=2))
    data=json.loads(path.read_text(encoding="utf-8-sig"))
    log=(root/'client.log').read_text(encoding="utf8",errors="replace")
    fixture=re.search(r'NATURAL_FIXTURE ordinary=true seed=(\d+) start=BlockPos\{([^}]+)',log)
    data['seed'],data['spawn']=fixture.groups()
    data['spawn']=re.sub('[xyz]=','',data['spawn'])
    home=re.findall(r'autonomy_home_recorded at=(.*)',log)
    data['home']=home[-1] if home else '—'
    result=re.findall(r'goal_terminal phase=(\w+).*?reason=([^ ]+)',log)
    data['result']='PASS' if 'NATURAL_DIAMOND_PICKAXE_PASSED' in log else result[-1][1] if result else 'TIMEOUT' if 'NATURAL_BUDGET_EXCEEDED' in log else 'INCOMPLETE'
    summary=(root.parent/'summary.md')
    if summary.exists():
        rec=next(line for line in summary.read_text(encoding='utf8').splitlines() if line.startswith('| '+root.name+' |'))
        data['wall'],data['rss'],data['cpu']=[s.strip() for s in rec.split('|')[3:6]]
    rows[label]=data
    path.write_text(json.dumps(data,indent=2))
load(Path(sys.argv[2])/'worker-3','neon')
for batch in ('base','before','after','forest','second','controls','routing','station','final','quarry','revisit','valley'):
    folder=out/batch
    if not (folder/'summary.md').exists():continue
    for root in sorted(folder.glob('worker-*')):load(root,batch+'-'+root.name.split('-')[-1])
def table(headers,fn):
    return '\n'.join(['| '+' | '.join(headers)+' |','|'+'---|'*len(headers)]+
                     ['| '+' | '.join(str(v) for v in [k]+fn(m))+' |' for k,m in rows.items()])
def q(obj):
    return ' / '.join(str(round(obj[i],4)) for i in ('p50','p95','p99')) if obj else '—'
def p(m,key,field,default='—'):return (m.get(key) or {}).get(field,default)
lines=['# Время исполнения и навигация','',
'Все естественные миссии выполняли исходный NaturalDiamondPickaxeGameTest в ordinary=true, Normal, с пустым инвентарём, генерацией структур, погодой, временем и мобами. Ограничение 18 000 активных тиков. Различный старт при spawnRadius=10 и случайность сущностей не позволяют считать это контролируемой парой по траектории. Метрики у неудачных миссий относятся к пройденной части и не являются временем успешного завершения. Прочерк означает отсутствие измерения.','',
'neon — архив 3561ae6. base — независимый исходный запуск e50e592. before — исходное поведение с измерителем 53a1593. after, forest, second и controls — промежуточный код 99b4104. station и final — проверка верстака b7db47a. quarry — 6337c2c. revisit и valley — итоговый d9f0767. routing — отклонённый опыт 3f3af35. Число после дефиса равно номеру работника. Рядом с отчётом лежит evidence/<строка>.json, сырой журнал находится в <волна>/worker-<номер>/client.log и run/mcaicore-flight.','',
table(['Запуск','Seed','Спавн X,Y,Z','HOME','Тики','Исход'],lambda m:[m['seed'],m['spawn'],m['home'],m.get('ticks','—'),m['result']]),'',
'## Взаимоисключающая разметка тиков','',
'Границы взяты от первой LeaseBound исключительно до MissionEnded включительно. Для записей без конца результат не экстраполируется. При совпадениях применяется приоритет слева направо. Сумма проверена программно. Так измеряется занятость, а не строгая причинная стоимость.','',
table(['Запуск','Установка','Бой','Еда¹','Разрушение','Печь','Крафт','Подбор','HOME','Восстановление','Движение','Переплан.','План','Ожидание','Прочее','Σ'],lambda m:[m['exclusive'].get(k,0) for k in ('place','combat','eat/use','break','smelt','craft','pickup','return','recovery','move','replan','plan','wait','other')]+[sum(m['exclusive'].values())] if 'exclusive' in m else ['—']*15),'',
'¹ using — приближение по использованию предмета. Нулевое значение не доказывает отсутствия питания. Бой включает подготовку MeleeExecutor, разрушение учитывает clickBlock и onPlayerDamageBlock, установка — PlacementAttempt. Печь и крафт размечены по шагу и операциям меню. Подбор включает подход, COLLECT и Receipt. HOME — активная обратная заявка. Восстановление включает паузу Guard, REJOIN и ESCAPE. Движение определяется по 3D сдвигу более 0,001 блока. Перепланирование учитывает явный RETRY или следующую заявку после CALC_FAILED, планирование — активный расчёт или доступную фазу PLANNING, ожидание — Wait и остаток активной заявки. Перекрытия сохранены в overlap.','',
'## Физическая работа и вычисления маршрутов','',
table(['Запуск','м','↑ м','↓ м','Движ. тиков¹','Повтор клеток','Цели','CALC_STARTED','След. сегмент','CALC_FAILED','NEXT_FAILED','Повтор²','Доля³','Интервал p50/95/99'],lambda m:[m.get(k,'—') for k in ('meters','up','down')]+[p(m,'overlap','move'),m.get('revisits','—'),m.get('requests','—')]+[p(m,'advisory',k,0) for k in ('CALC_STARTED','NEXT_SEGMENT_CALC_STARTED','CALC_FAILED','NEXT_CALC_FAILED')]+[m.get('repeatedAfterCalcFailure','—'),m.get('usefulFraction','—'),q(m.get('gap'))]),'',
'¹ Независимо от основной категории. Расстояние суммирует смещения WorldKeyframe/WorldDelta, включая прыжки и возможные коррекции. Повтор — повторный вход в XYZ-клетку после выхода, включая оправданный возврат. Цель — заявка RouteRequested, иногда с несколькими концами. Нативные расчёты и их отказы — наблюдаемые события Baritone, они не тождественны числу новых целей или завершённых действий.','',
'² Точное совпадение множества записанных кандидатов, назначения и исходной клетки после CALC_FAILED. Если журнал ограничивает кандидатов, оценка приближённая. ³ Доля тиков с попыткой разрушения, установки, атаки, действием меню либо квитанцией. Это показатель активности, он включает неуспешные попытки, а не доля полученных полезных результатов. Интервалы в тиках между такими событиями. failures в JSON — сообщения об ошибках, включая повторы первой причины. Исходы отдельных заявок приведены в cancels и segments.','',
'## Нагрузка','',
table(['Запуск','Секунды','CPU с','RSS пик МБ','Паузы GC / сумма мс','Capture p50/95/99 мс','Ядро p50/95/99 мс','Макс. мс','Тики >1,5 мс','Пропуски'],lambda m:[m.get(k,'—') for k in ('wall','cpu','rss')]+[str(m['gc']['n'])+' / '+str(m['gc']['total']) if m.get('gc') else '—',q(m.get('capture')),q(m.get('activeCore')),p(m,'activeCore','maximum'),sum(m['slowTicks'].values()) if m.get('activeCore') else '—',m.get('gaps','—')]),'',
'CaptureTiming измеряет snapshotNs + hooksNs всего журнала. Ядро — wall-time внутри вызова control.runLocked(connectedTick) по активным тикам с записью Flight, включая паузы ОС. Не охватывает все фоновые расчёты Baritone, сервер и рендер. Квантили берутся по индексу floor(p·(n−1)). Не следует вычитать один p99 из другого. Память и CPU относятся ко всему процессу клиента с интегрированным сервером, CPU суммируется по потокам. Паузы G1 взяты из run/gc.log за весь процесс, включая загрузку. Работники изолированы по каталогам, но используют общий CPU, GPU и RAM. В пике запущено шесть клиентов, часть времени шла сборка. Сравнение скоростей и хвостов распределения описательное.']
(out/'EXECUTION_BENCHMARKS.md').write_text('\n'.join(lines)+'\n',encoding='utf8')
