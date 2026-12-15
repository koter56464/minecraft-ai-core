from pathlib import Path
import sys,json,re,math
from flight import analyze, stats
import gzip
from geometry import measure
out=Path(sys.argv[1])
rows={}
(out/'evidence').mkdir(parents=True, exist_ok=True)
refresh='--refresh' in sys.argv[3:]
def load(root,label):
    path=out/'evidence'/(label+'.json')
    if refresh or not path.exists() or path.stat().st_size==0:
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
    if not result:
        result=re.findall(r'Natural survival diamond goal failed elapsed=\d+ State\[phase=(\w+),.*?reason=([^\]]+)',log)
    data['result']='PASS' if 'NATURAL_DIAMOND_PICKAXE_PASSED' in log else result[-1][1] if result else 'TIMEOUT' if 'NATURAL_BUDGET_EXCEEDED' in log else 'INCOMPLETE'
    summary=(root.parent/'summary.md')
    if summary.exists():
        rec=next(line for line in summary.read_text(encoding='utf8').splitlines() if line.startswith('| '+root.name+' |'))
        data['wall'],data['rss'],data['cpu']=[s.strip() for s in rec.split('|')[3:6]]
    if 'verifiedTicks' not in data and 'ticks' in data:
        verified=set()
        for file in root.rglob('*.jsonl.gz'):
            with gzip.open(file, 'rt', encoding='utf8') as stream:
                for line in stream:
                    if '"Receipt"' not in line: continue
                    e=json.loads(line)
                    if (e['kind']=='Receipt' and e['source']=='integrated'
                        and e['payload'].get('attribution')=='CONFIRMED'
                        and e['payload'].get('executor')=='CREDITED'
                        and data['start']<e['worldTick']<=data['end']):
                        verified.add(e['worldTick'])
        times=sorted(verified)
        data['verifiedTicks']=len(times)
        data['verifiedGap']=stats([b-a for a,b in zip(times,times[1:])])
        data['verifiedFraction']=round(len(times)/data['ticks'],5)
        data['failedLegs']=sum(data['cancels'].get(key,0) for key in
            ('CALC_FAILED','PLANNING_TIMEOUT','STALLED','DRIFTED_DURING_SETTLE','STOPPED_WITHOUT_VERIFIED_ARRIVAL'))
    if 'ticks' in data:
        path2=out/'evidence'/(label+'.geometry.json')
        if refresh or not path2.exists():
            path2.write_text(json.dumps(measure(root,data['start'],data['end']),indent=2))
        d=json.loads(path2.read_text())
        data['geometry']=[d[k] for k in ('full','links','chord','gaps','cancelledMeters')]
    if 'ticks' in data:
        assert data['ticks']==sum(data['exclusive'].values()), label
        if data.get('activeCore'):
            assert data['activeCore']['n']==data['ticks'], label
    rows[label]=data
    path.write_text(json.dumps(data,indent=2))
load(Path(sys.argv[2])/'worker-3','neon')
for batch in ('base','before','after','forest','second','controls','routing','station','final','quarry','revisit','valley','candidate','natural-site'):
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
'neon — архив 3561ae6. base — независимый исходный запуск e50e592. before — исходное поведение с измерителем 53a1593. after, forest, second и controls — промежуточный код 99b4104. station и final — проверка верстака b7db47a. quarry — 6337c2c. revisit и valley — d9f0767. candidate — 2d3398e. natural-site — 5fc0793. routing — отклонённый опыт 3f3af35. Число после дефиса равно номеру работника. Рядом с отчётом лежит evidence/<строка>.json, сырой журнал находится в <волна>/worker-<номер>/client.log и run/mcaicore-flight.','',
table(['Запуск','Seed','Спавн X,Y,Z','HOME','Тики','Исход'],lambda m:[m['seed'],m['spawn'],m['home'],m.get('ticks','—'),m['result']]),'',
'## Взаимоисключающая разметка тиков','',
'Границы взяты от первой LeaseBound исключительно до MissionEnded включительно. Для записей без конца результат не экстраполируется. При совпадениях применяется приоритет слева направо. Сумма проверена программно. Так измеряется занятость, а не строгая причинная стоимость.','',
table(['Запуск','Установка','Бой','Еда¹','Разрушение','Печь','Крафт','Подбор','HOME','Восстановление','Движение','Переплан.','План','Ожидание','Прочее','Σ'],lambda m:[m['exclusive'].get(k,0) for k in ('place','combat','eat/use','break','smelt','craft','pickup','return','recovery','move','replan','plan','wait','other')]+[sum(m['exclusive'].values())] if 'exclusive' in m else ['—']*15),'',
'¹ using — приближение по использованию предмета. Нулевое значение не доказывает отсутствия питания. Бой включает подготовку MeleeExecutor, разрушение учитывает clickBlock и onPlayerDamageBlock, установка — PlacementAttempt. Печь и крафт размечены по шагу и операциям меню. Подбор включает подход, COLLECT и Receipt. HOME — активная обратная заявка. Восстановление включает паузу Guard, REJOIN и ESCAPE. Движение определяется по 3D сдвигу более 0,001 блока. Перепланирование учитывает явный RETRY или следующую заявку после CALC_FAILED, планирование — активный расчёт или доступную фазу PLANNING, ожидание — Wait и остаток активной заявки. Перекрытия сохранены в overlap.','',
'## Физическая работа и вычисления маршрутов','',
table(['Запуск','м','↑ м','↓ м','Движ. тиков¹','Повтор клеток','Цели','CALC_STARTED','След. сегмент','CALC_FAILED','NEXT_FAILED','Повтор²','Доля³','Интервал p50/95/99'],lambda m:[m.get(k,'—') for k in ('meters','up','down')]+[p(m,'overlap','move'),m.get('revisits','—'),m.get('requests','—')]+[p(m,'advisory',k,0) for k in ('CALC_STARTED','NEXT_SEGMENT_CALC_STARTED','CALC_FAILED','NEXT_CALC_FAILED')]+[m.get('repeatedAfterCalcFailure','—'),m.get('usefulFraction','—'),q(m.get('gap'))]),'',
'¹ Независимо от основной категории. Расстояние суммирует смещения WorldKeyframe/WorldDelta, включая прыжки и возможные коррекции. Повтор — повторный вход в XYZ-клетку после выхода, включая оправданный возврат. Цель — заявка RouteRequested, иногда с несколькими концами. Нативные расчёты и их отказы — наблюдаемые события Baritone, они не тождественны числу новых целей или завершённых действий.','',
'² Точное совпадение множества записанных кандидатов, назначения и исходной клетки после CALC_FAILED. Если журнал ограничивает кандидатов, оценка приближённая. ³ Доля тиков с попыткой разрушения, установки, атаки, действием меню либо квитанцией. Это показатель активности, он включает неуспешные попытки, а не доля полученных полезных результатов. Интервалы в тиках между такими событиями. failures в JSON — сообщения об ошибках, включая повторы первой причины. Исходы отдельных заявок приведены в cancels и segments.','',
'## Подтверждённые события и отказы','',
table(['Запуск','Тики с приёмом','Доля тиков','Интервал p50/95/99','Максимум','Неуспешные заявки¹'],lambda m:[m.get('verifiedTicks','—'),m.get('verifiedFraction','—'),q(m.get('verifiedGap')),p(m,'verifiedGap','maximum'),m.get('failedLegs','—')]),'',
'Узкий показатель полезной активности учитывает только тики с Receipt из integrated, CONFIRMED и CREDITED, максимум один раз за тик. Он охватывает и попутную добычу, исключает успешный крафт, возврат, разрушаемые без подбора блоки и охрану. Это измеримый интервал между реальными поступлениями, а не универсальная оценка полезности. ¹ Подсчитаны события отмены с CALC_FAILED, PLANNING_TIMEOUT, STALLED, DRIFTED_DURING_SETTLE или STOPPED_WITHOUT_VERIFIED_ARRIVAL. Одна неудача не означает провал задачи. Отказы до отправки цели в счётчик не входят.','',
'## Длина серий ступеней и роль исполнителя','',
table(['Запуск','Траектория, м','Прямые участки, м','По прямой за серию, м','Между заявками, м','Путь при отказах¹, м'],lambda m:m.get('geometry',['—']*5)),'',
'По порядку seq берутся серии как минимум из двух последовательных завершившихся заявок GOAL_EXCAVATION_STEP. Первая колонка суммирует фактическую длину внутри них, вторая соединяет начало и конец каждой заявки прямой, третья соединяет начало и конец каждой серии. Четвёртая показывает смещение между концом и началом соседних заявок внутри серий. Первая разница отражает искривление движения, в том числе прыжки, вторая характеризует выбор цепочки промежуточных позиций. Прямые могут проходить сквозь породу. Ни одна разница не является гарантированным выигрышем. ¹ Последний столбец учитывает все назначения маршрутов из пяти категорий отказа выше, включая подходы к руде. Дистанция в нём может оставаться полезной. Сырые точки и серии приведены в evidence/*.geometry.json. Из-за порядка публикации на границах тиков результаты могут немного отличаться от сумм по worldTick.','',
'## Нагрузка','',
table(['Запуск','Секунды','CPU с','RSS пик МБ','Паузы GC / сумма мс','Capture p50/95/99 мс','Ядро p50/95/99 мс','Макс. мс','Тики >1,5 мс','Пропуски'],lambda m:[m.get(k,'—') for k in ('wall','cpu','rss')]+[str(m['gc']['n'])+' / '+str(m['gc']['total']) if m.get('gc') else '—',q(m.get('capture')),q(m.get('activeCore')),p(m,'activeCore','maximum'),sum(m['slowTicks'].values()) if m.get('activeCore') else '—',m.get('gaps','—')]),'',
'CaptureTiming измеряет snapshotNs + hooksNs всего журнала. Ядро — wall-time внутри вызова control.runLocked(connectedTick) по активным тикам с записью Flight, включая паузы ОС. Не охватывает все фоновые расчёты Baritone, сервер и рендер. Квантили берутся по индексу floor(p·(n−1)). Не следует вычитать один p99 из другого. Память и CPU относятся ко всему процессу клиента с интегрированным сервером, CPU суммируется по потокам. Паузы G1 взяты из run/gc.log за весь процесс, включая загрузку. Работники изолированы по каталогам, но используют общий CPU, GPU и RAM. В пике запущено шесть клиентов, часть времени шла сборка. Сравнение скоростей и хвостов распределения описательное.']
lines.extend(['','## Сверка и интерпретация','',
    'Серверный elapsed отличается от интервала Flight в следующих строках (сервер / Flight) — '+
    ', '.join(k+' '+str(d['server'][-1])+' / '+str(d['ticks']) for k,d in rows.items() if d.get('server') and 'ticks' in d and int(d['server'][-1])!=d['ticks'])+'.',
    'В сопоставимой паре before-1 и after-1 время уменьшилось на 3 997 тиков. Расход на разрушение при поиске алмазов изменился с 8 312 до 4 203 тиков. Расстояние при этом выросло на 20,27 м. Нет оснований приписывать разницу исключительно навигации. В более быстром исходном base-0 маршрут оказался короче обоих. Сиды совпадают, стартовые клетки и последовательности наблюдений различаются.',
    'В before-1 и after-0 есть сообщения сервера о задержке (Can’t keep up). Не измерялись распределение фоновой нагрузки между LLM и прочими программами, частоты CPU и GPU, энергопотребление или CPU именно Baritone. Максимумы в evidence/*.spikes.json берутся за весь сеанс, в том числе до начала интервала миссии.'])
(out/'EXECUTION_BENCHMARKS.md').write_text('\n'.join(lines)+'\n',encoding='utf8')
