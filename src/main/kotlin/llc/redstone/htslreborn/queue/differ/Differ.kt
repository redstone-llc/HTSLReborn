package llc.redstone.htslreborn.queue.differ

import llc.redstone.htslreborn.HTSLReborn
import llc.redstone.htslreborn.HTSLReborn.JAVERS
import llc.redstone.htslreborn.config.HTSLConfig
import llc.redstone.htslreborn.data.*
import llc.redstone.htslreborn.queue.*
import llc.redstone.htslreborn.queue.Container.enterContext
import llc.redstone.htslreborn.queue.exporter.Exporter
import llc.redstone.htslreborn.queue.importer.Importer
import llc.redstone.htslreborn.queue.importer.Importer.handleActions
import llc.redstone.htslreborn.queue.importer.Importer.handleConditions
import llc.redstone.htslreborn.queue.importer.Importer.handleProperty
import llc.redstone.htslreborn.ui.working.ContainerQueueEntry
import llc.redstone.htslreborn.utils.MenuUtils
import llc.redstone.htslreborn.utils.MenuUtils.ACTION_SLOTS
import llc.redstone.htslreborn.utils.PredicateUtils.NameMatch
import llc.redstone.htslreborn.utils.PredicateUtils.NameMatch.NameContains
import llc.redstone.htslreborn.utils.PredicateUtils.NameMatch.NameExact
import llc.redstone.htslreborn.utils.ToastUtils
import net.minecraft.world.inventory.ContainerInput
import org.javers.core.diff.changetype.container.*
import java.nio.file.Path
import kotlin.reflect.KProperty1
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

object Differ : BuildableContainer {
    fun process(
        containers: List<ScriptContainer>,
        path: Path,
        context: ImportContext? = null,
        target: ContextTarget? = null,
        useCache: Boolean = true,
    ) {
        Queue.containers.addAll(containers.mapIndexed { index, container ->
            if (index == 0 && context != null && target != null && container.context == ImportContext.DEFAULT) {
                container.context = context
                container.target = target
            }
            ContainerQueueEntry(container, Differ, path, useCache)
        })
    }

    override fun build(container: ScriptContainer?, exportFrom: Int, path: Path?): List<Operation> {
        if (container == null) error("No container to diff")
        val ops = mutableListOf<Operation>()
        if (container.context == ImportContext.DEFAULT && !MenuUtils.isActionContainerOpen()) {
            ToastUtils.skippingClosedContainer(container.context)
            return ops
        }
        ops += buildContainer(container,  exportFrom)
        return ops
    }

    private fun buildContainer(container: ScriptContainer, exportFrom: Int): List<Operation> {
        val allowCache = Queue.containers.getOrNull(Queue.tasksStarted - 1)?.useCache != false
        val cached = if (allowCache && exportFrom == 0 && DiffSession.phase != DiffSession.Phase.EDIT) {
            ImportCache.load(container)
        } else {
            null
        }
        if (cached != null) {
            HTSLReborn.LOGGER.info("Diffing {} from the cached import", ImportCache.key(container))
            val builder = OperationBuilder()
            builder.apply {
                enterContext(container)
                +Operation.DiffPhase(DiffSession.Phase.EDIT)
                +Operation.Callback {
                    Queue.addAll(handleActions(cached, container.actions), 0)
                    Status.Success
                }
            }
            return builder.ops
        }

        val ops = mutableListOf<Operation>()
        ops += Operation.DiffPhase(DiffSession.Phase.EXPORT)
        ops += Exporter.build(container, exportFrom = exportFrom)
        ops += Operation.DiffPhase(DiffSession.Phase.EDIT)
        ops += Operation.Callback {
            Queue.addAll(handleActions(Exporter.actions, container.actions), 0)
            Status.Success
        }
        return ops
    }

    fun handleActions(oldActions: List<Action>, newActions: List<Action>): List<Operation> {
        val diff = JAVERS.compare(oldActions, newActions)
        if (HTSLConfig.data.debugMode) HTSLReborn.LOGGER.info("Diffing actions: ${diff.prettyPrint()}")
        val changes = diff.getChangesByType(ListChange::class.java).getOrNull(0)?.changes?.reversed() ?: return emptyList()
        val indexMutations = mutableListOf<(Int) -> Int>()

        var newIndex = oldActions.size - 1
        val sim = oldActions.toMutableList()
        val relocations = relocationsFor(changes, oldActions)

        val builder = OperationBuilder()
        builder.apply {
            for (change in changes) {
                var index = change.index
                if (!(change is ValueAdded && !relocations.any { it.anchor === change })) {
                    for (mutation in indexMutations) {
                        index = mutation.invoke(index)
                    }
                }
                println(change.toString())
                println(index)
                if (relocations.any { it.partner === change }) continue
                +Operation.OpenMenu(NameContains("Actions"), checkIfOpened = true)

                val relocation = relocations.find { it.anchor === change }
                if (relocation != null) {
                    val liveFrom = sim.indexOfFirst { it === relocation.origin }
                    if (liveFrom >= 0) {
                        val dest = relocation.toIndex.coerceIn(0, sim.lastIndex)
                        if (HTSLConfig.data.debugMode) {
                            HTSLReborn.LOGGER.info("Moving action '{}' from {} to {}", relocation.origin, liveFrom, dest)
                        }
                        indexMutations.add { num ->
                            when (num) {
                                in dest..<liveFrom -> num + 1
                                in liveFrom..<dest -> num - 1
                                else -> num
                            }
                        }
                        moveListEntry(liveFrom, dest, NameContains("Actions"))
                        if (liveFrom != dest) {
                            val item = sim.removeAt(liveFrom)
                            sim.add(dest, item)
                        }
                        continue
                    }
                    relocations.remove(relocation)
                }

                fun handleAdd(action: Action) {
                    newIndex += 1
                    val insertAt = if (index >= newIndex) newIndex else index
                    if (insertAt in 0..sim.size) sim.add(insertAt, action)
                    if (index >= newIndex) {
                        handleActions(listOf(action))
                        +Operation.OpenMenu(NameContains("Actions"))
                    } else {
                        val (page, slot) = MenuUtils.getSlotAndPage(newIndex)
                        val (indexPage, indexSlot) = MenuUtils.getSlotAndPage(index)
                        handleActions(listOf(action))
                        +Operation.GotoPage(page)
                        +Operation.OpenMenu(NameContains("Actions"))
                        var counter = 0
                        var (currentPage, currentSlot) = MenuUtils.getSlotAndPage(newIndex)
                        while (currentSlot != indexSlot || currentPage != indexPage) {
                            counter += 1
                            +Operation.Click(ACTION_SLOTS[currentSlot], 0, ContainerInput.QUICK_MOVE)
                            +Operation.OpenMenu(NameContains("Actions"))
                            val (newPage, newSlot) = MenuUtils.getSlotAndPage(newIndex - counter)
                            currentPage = newPage
                            currentSlot = newSlot
                            +Operation.GotoPage(currentPage)
                        }
                        indexMutations.add { num ->
                            if (num >= index) num + 1
                            else num
                        }
                    }
                }

                fun handleRemove() {
                    val (page, slot) = MenuUtils.getSlotAndPage(index)
                    newIndex -= 1
                    if (index in sim.indices) {
                        sim.removeAt(index)
                        indexMutations.add { num ->
                            if (num > index) num - 1
                            else num
                        }
                    }
                    +Operation.GotoPage(page)
                    +Operation.Click(ACTION_SLOTS[slot], 1)
                    +Operation.OpenMenu(NameContains("Actions"))
                }

                when (change) {
                    is ValueAdded -> {
                        val action = change.addedValue as? Action ?: continue
                        handleAdd(action)
                    }

                    is ValueRemoved -> {
                        handleRemove()
                    }

                    is ElementValueChange -> {
                        val oldValue = change.leftValue as? Action ?: continue
                        val newValue = change.rightValue as? Action ?: continue

                        val (page, slot) = MenuUtils.getSlotAndPage(index)

                        +Operation.GotoPage(page)
                        if (oldValue::class != newValue::class) {
                            handleRemove()
                            handleAdd(newValue)
                        } else {
                            updateAction(ACTION_SLOTS[slot], oldValue, newValue)
                        }
                    }
                }
            }
        }
        return builder.ops
    }

    fun handleConditions(oldActions: List<Condition>, newActions: List<Condition>): List<Operation> {
        val diff = JAVERS.compare(oldActions, newActions)
        val changes = diff.getChangesByType(ListChange::class.java).getOrNull(0)?.changes?.reversed() ?: return emptyList()
        val indexMutations = mutableListOf<(Int) -> Int>()

        var newIndex = oldActions.size - 1
        val sim = oldActions.toMutableList()

        val builder = OperationBuilder()
        builder.apply {
            for (change in changes) {
                var index = change.index
                for (mutation in indexMutations) {
                    index = mutation.invoke(index)
                }
                +Operation.OpenMenu(NameExact("Edit Conditions"), checkIfOpened = true)

                fun handleAdd(action: Condition) {
                    newIndex += 1
                    val insertAt = if (index >= newIndex) newIndex else index
                    if (insertAt in 0..sim.size) sim.add(insertAt, action)
                    if (index >= newIndex) {
                        handleConditions(listOf(action))
                        +Operation.OpenMenu(NameExact("Edit Conditions"))
                    } else {
                        val (page, slot) = MenuUtils.getSlotAndPage(newIndex)
                        val (indexPage, indexSlot) = MenuUtils.getSlotAndPage(index)
                        handleConditions(listOf(action))
                        +Operation.GotoPage(page)
                        +Operation.OpenMenu(NameExact("Edit Conditions"))
                        var counter = 0
                        var (currentPage, currentSlot) = MenuUtils.getSlotAndPage(newIndex)
                        while (currentSlot != indexSlot || currentPage != indexPage) {
                            counter += 1
                            +Operation.Click(ACTION_SLOTS[currentSlot], 0, ContainerInput.QUICK_MOVE)
                            +Operation.OpenMenu(NameExact("Edit Conditions"))
                            val (newPage, newSlot) = MenuUtils.getSlotAndPage(newIndex - counter)
                            currentPage = newPage
                            currentSlot = newSlot
                            +Operation.GotoPage(currentPage)
                        }
                        indexMutations.add { num ->
                            if (num >= index) num + 1
                            else num
                        }
                    }
                }

                fun handleRemove() {
                    val (page, slot) = MenuUtils.getSlotAndPage(index)
                    newIndex -= 1
                    if (index in sim.indices) {
                        sim.removeAt(index)
                        indexMutations.add { num ->
                            if (num > index) num - 1
                            else num
                        }
                    }
                    +Operation.GotoPage(page)
                    +Operation.Click(ACTION_SLOTS[slot], 1)
                    +Operation.OpenMenu(NameExact("Edit Conditions"))
                }

                when (change) {
                    is ValueAdded -> {
                        val action = change.addedValue as? Condition ?: continue
                        handleAdd(action)
                    }

                    is ValueRemoved -> {
                        handleRemove()
                    }

                    is ElementValueChange -> {
                        val oldValue = change.leftValue as? Condition ?: continue
                        val newValue = change.rightValue as? Condition ?: continue

                        val (page, slot) = MenuUtils.getSlotAndPage(index)

                        +Operation.GotoPage(page)
                        if (oldValue::class != newValue::class) {
                            handleRemove()
                            handleAdd(newValue)
                        } else {
                            updateCondition(ACTION_SLOTS[slot], oldValue, newValue)
                        }
                    }
                }
            }
        }
        return builder.ops
    }

    fun OperationBuilder.updateCondition(slotId: Int, oldValue: Condition, newValue: Condition) {
        val parameters = oldValue::class.primaryConstructor!!.parameters.toMutableList()
        val conditionProperties = oldValue.javaClass.kotlin.memberProperties

        if (parameters.isEmpty()) return

        +Operation.Click(slotId)

        val properties = mutableListOf<KProperty1<Condition, *>>()
        for (parm in parameters) {
            properties.add(conditionProperties.find { it.name == parm.name } ?: continue)
        }

        properties.add(0, conditionProperties.find { it.name == "inverted" } ?: return)

        if (newValue is Condition.VariableRequirement) {
            properties.add(0, conditionProperties.find { it.name == "holder" } ?: return)
        }

        for ((index, property) in properties.withIndex()) {
            val oldPropValue = property.get(oldValue)
            val newPropValue = property.get(newValue)
            if (oldPropValue != newPropValue) {
                +Operation.OpenMenu(NameExact("Settings"), checkIfOpened = true)
                val slot = ACTION_SLOTS[index]
                handleProperty(property, newPropValue, oldPropValue, slot, 0)
                +Operation.OpenMenu(NameExact("Settings"))
            }
        }
        +Operation.OpenMenu(NameExact("Settings"), checkIfOpened = true)
        +Operation.ClickItem(Importer.MenuItems.BACK)

    }

    fun OperationBuilder.updateAction(slotId: Int, oldValue: Action, newValue: Action) {
        val parameters = oldValue::class.primaryConstructor!!.parameters.toMutableList()
        val actionProperties = oldValue.javaClass.kotlin.memberProperties

        if (parameters.isEmpty()) return

        +Operation.Click(slotId)
        if (oldValue is Action.Conditional && newValue is Action.Conditional) {
            handleConditional(oldValue, newValue)
            return
        }

        if (oldValue is Action.RandomAction && newValue is Action.RandomAction) {
            val actionsDiff = JAVERS.compare(oldValue.actions, newValue.actions)
            if (actionsDiff.changes.isNotEmpty()) {
                +Operation.OpenMenu(NameExact("Action Settings"), checkIfOpened = true)
                +Operation.Click(10)
                +Operation.OpenMenu(NameExact("Edit Actions"), checkIfOpened = true)
                handleActions(oldValue.actions, newValue.actions).forEach { +it }
                +Operation.OpenMenu(NameExact("Edit Actions"), checkIfOpened = true)
                +Operation.ClickItem(Importer.MenuItems.BACK)
            }
            return
        }

        val properties = mutableListOf<KProperty1<Action, *>>()
        for (parm in parameters) {
            properties.add(actionProperties.find { it.name == parm.name } ?: continue)
        }

        if (newValue is Action.ChangeVariable) {
            properties.add(0, actionProperties.find { it.name == "holder" } ?: return)
        }

        for ((index, property) in properties.withIndex()) {
            val oldPropValue = property.get(oldValue)
            val newPropValue = property.get(newValue)
            if (oldPropValue != newPropValue) {
                +Operation.OpenMenu(NameExact("Action Settings"), checkIfOpened = true)
                val slot = ACTION_SLOTS[index]
                handleProperty(property, newPropValue, oldPropValue, slot, 0)
                +Operation.OpenMenu(NameExact("Action Settings"))
            }
        }
        +Operation.OpenMenu(NameExact("Action Settings"), checkIfOpened = true)
        +Operation.ClickItem(Importer.MenuItems.BACK)
    }

    fun OperationBuilder.handleConditional(oldConditional: Action.Conditional, newConditional: Action.Conditional) {
        val condDiff = JAVERS.compare(oldConditional.conditions, newConditional.conditions)
        if (condDiff.changes.isNotEmpty()) {
            +Operation.OpenMenu(NameExact("Action Settings"), checkIfOpened = true)
            +Operation.Click(10)
            +Operation.OpenMenu(NameExact("Edit Conditions"))
            handleConditions(oldConditional.conditions, newConditional.conditions).forEach { +it }
            +Operation.OpenMenu(NameExact("Edit Conditions"), checkIfOpened = true)
            +Operation.ClickItem(Importer.MenuItems.BACK)
        }
        if (oldConditional.matchAnyCondition != newConditional.matchAnyCondition) {
            +Operation.OpenMenu(NameExact("Action Settings"), checkIfOpened = true)
            +Operation.Click(11)
            +Operation.OpenMenu(NameExact("Action Settings"))
        }

        val ifDiff = JAVERS.compare(oldConditional.ifActions, newConditional.ifActions)
        if (ifDiff.changes.isNotEmpty()) {
            +Operation.OpenMenu(NameExact("Action Settings"), checkIfOpened = true)
            +Operation.Click(12)
            +Operation.OpenMenu(NameExact("Edit Actions"))
            handleActions(oldConditional.ifActions, newConditional.ifActions).forEach { +it }
            +Operation.OpenMenu(NameExact("Edit Actions"), checkIfOpened = true)
            +Operation.ClickItem(Importer.MenuItems.BACK)
        }

        val elseDif = JAVERS.compare(oldConditional.elseActions, newConditional.elseActions)
        if (elseDif.changes.isNotEmpty()) {
            +Operation.OpenMenu(NameExact("Action Settings"), checkIfOpened = true)
            +Operation.Click(13)
            +Operation.OpenMenu(NameExact("Edit Actions"))
            handleActions(oldConditional.elseActions, newConditional.elseActions).forEach { +it }
            +Operation.OpenMenu(NameExact("Edit Actions"), checkIfOpened = true)
            +Operation.ClickItem(Importer.MenuItems.BACK)
        }

        +Operation.OpenMenu(NameExact("Action Settings"), checkIfOpened = true)
        +Operation.ClickItem(Importer.MenuItems.BACK)
    }

    private class ListRelocation(
        val anchor: ContainerElementChange,
        val partner: ContainerElementChange,
        val origin: Any,
        val toIndex: Int,
    )

    private fun relocationsFor(
        changes: List<ContainerElementChange>,
        old: List<*>,
    ): MutableList<ListRelocation> {
        val availableAdds = changes.filterIsInstance<ValueAdded>().toMutableList()
        val relocations = mutableListOf<ListRelocation>()
        for ((removedPos, change) in changes.withIndex()) {
            if (change !is ValueRemoved) continue
            val removedValue = change.removedValue ?: continue
            val addPosInRemaining = availableAdds.indexOfFirst { it.addedValue == removedValue }
            if (addPosInRemaining < 0) continue
            val added = availableAdds.removeAt(addPosInRemaining)
            val from = change.index ?: continue
            val to = added.index ?: continue
            val origin = old.getOrNull(from) ?: continue
            if (origin != removedValue) continue
            val addedPos = changes.indexOfFirst { it === added }
            val anchor = if (removedPos <= addedPos) change else added
            val partner = if (anchor === change) added else change
            relocations += ListRelocation(anchor, partner, origin, to)
        }
        return relocations
    }

    fun OperationBuilder.moveListEntry(from: Int, to: Int, menu: NameMatch) {
        if (from == to) return
        var current = from
        if (from > to) {
            while (current > to) {
                val (page, slot) = MenuUtils.getSlotAndPage(current)
                +Operation.GotoPage(page)
                +Operation.Click(ACTION_SLOTS[slot], 0, ContainerInput.QUICK_MOVE)
                +Operation.OpenMenu(menu)
                current--
            }
        } else {
            while (current < to) {
                val (page, slot) = MenuUtils.getSlotAndPage(current + 1)
                +Operation.GotoPage(page)
                +Operation.Click(ACTION_SLOTS[slot], 0, ContainerInput.QUICK_MOVE)
                +Operation.OpenMenu(menu)
                current++
            }
        }
    }
}