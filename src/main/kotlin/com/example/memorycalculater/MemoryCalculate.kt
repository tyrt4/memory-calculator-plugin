package com.example.memorycalculator

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.ui.Messages
import com.intellij.psi.*
import com.intellij.psi.util.PsiTreeUtil

/**
 * Действие для расчета использования памяти в коде.
 *
 * Плагин анализирует Java/Kotlin код вокруг курсора и оценивает
 * объем используемой памяти для переменных, объектов и массивов.
 *
 * @author Зиновьев Николай, M3103
 * @version 1.0
 * @since 2025
 */
class MemoryCalculatorAction : AnAction("Calculate Memory Usage") {

    /**
     * Выполняется при выборе действия пользователем.
     *
     * Анализирует код вокруг текущей позиции курсора и отображает
     * диалоговое окно с расчетом использования памяти.
     *
     * @param e событие действия, содержащее контекст выполнения
     */
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.PSI_FILE) ?: return

        try {
            val element = psiFile.findElementAt(editor.caretModel.offset)
            val targetElement = PsiTreeUtil.getParentOfType(element, PsiMethod::class.java)
                ?: PsiTreeUtil.getParentOfType(element, PsiClass::class.java)
                ?: psiFile

            val totalMemory = calculateMemoryUsage(targetElement)
            Messages.showInfoMessage(
                "Estimated memory usage: $totalMemory bytes",
                "Memory Calculation"
            )
        } catch (ex: Exception) {
            Messages.showErrorDialog("Error calculating memory: ${ex.message}", "Calculation Error")
        }
    }

    /**
     * Обновляет состояние действия (доступно/недоступно).
     *
     * Действие доступно только когда открыт редактор с Java/Kotlin файлом
     * и есть активный PSI элемент для анализа.
     *
     * @param e событие для проверки контекста выполнения
     */
    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.EDITOR)
        val psiFile = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.PSI_FILE)
        e.presentation.isEnabledAndVisible = project != null && editor != null && psiFile != null
    }

    /**
     * Вычисляет использование памяти для PSI элемента.
     *
     * @param element PSI элемент для анализа (метод, класс или файл)
     * @return общий объем используемой памяти в байтах
     */
    private fun calculateMemoryUsage(element: PsiElement): Long {
        val calculator = MemoryCalculatorVisitor()
        element.accept(calculator)
        return calculator.totalMemory
    }
}

/**
 * Посетитель PSI элементов для анализа использования памяти.
 *
 * Рекурсивно обходит AST дерево кода и вычисляет объем памяти,
 * используемый переменными, объектами и массивами.
 *
 * @property totalMemory накопленный объем памяти в байтах
 * @author [Ваше ФИО], [Ваша группа]
 * @version 1.0
 */
class MemoryCalculatorVisitor : PsiRecursiveElementVisitor() {

    /**
     * Текущий общий объем используемой памяти.
     */
    var totalMemory: Long = 0

    /**
     * Обрабатывает посещение PSI элемента.
     *
     * Выбирает соответствующий обработчик в зависимости от типа элемента.
     *
     * @param element посещаемый PSI элемент
     */
    override fun visitElement(element: PsiElement) {
        when (element) {
            is PsiLocalVariable -> handleVariable(element)
            is PsiField -> handleVariable(element)
            is PsiNewExpression -> handleNewExpression(element)
        }
        super.visitElement(element)
    }

    /**
     * Обрабатывает переменные (локальные и поля класса).
     *
     * Добавляет к общему объему памяти размер типа переменной.
     *
     * @param variable анализируемая переменная
     */
    private fun handleVariable(variable: PsiVariable) {
        totalMemory += getTypeSize(variable.type)
    }

    /**
     * Обрабатывает выражения создания новых объектов и массивов.
     *
     * @param expr выражение создания нового объекта
     */
    private fun handleNewExpression(expr: PsiNewExpression) {
        when (val type = expr.type) {
            is PsiArrayType -> {
                val arraySize = calculateArraySize(expr, type)
                totalMemory += arraySize
            }
            else -> {
                totalMemory += getTypeSize(type)
            }
        }
    }

    /**
     * Вычисляет размер массива на основе выражения создания.
     *
     * Анализирует инициализатор массива или выражение размера для
     * определения точного количества элементов.
     *
     * @param expr выражение создания массива
     * @param arrayType тип массива
     * @return расчетный размер массива в байтах
     */
    private fun calculateArraySize(expr: PsiNewExpression, arrayType: PsiArrayType): Long {
        val componentSize = getTypeSize(arrayType.componentType)

        // Анализ инициализатора массива
        val initializer = expr.arrayInitializer
        if (initializer != null) {
            val elementCount = initializer.initializers.size
            return 16 + componentSize * elementCount
        }

        // Анализ выражения размера массива
        val dimensions = expr.arrayDimensions
        if (dimensions.isNotEmpty()) {
            val dimension = dimensions[0]
            if (dimension is PsiLiteralExpression) {
                val length = (dimension.value as? Number)?.toLong() ?: 10L
                return 16 + componentSize * length
            }
        }

        // Значение по умолчанию, если размер не удалось определить
        return 16 + componentSize * 10
    }

    /**
     * Определяет размер типа данных в байтах.
     *
     * Возвращает фиксированные размеры для примитивных типов и
     * размер ссылки для объектных типов и массивов.
     *
     * @param type тип данных для анализа
     * @return размер типа в байтах
     */
    private fun getTypeSize(type: PsiType?): Long {
        return when (type?.canonicalText) {
            "byte", "boolean" -> 1
            "short", "char" -> 2
            "int", "float" -> 4
            "long", "double" -> 8
            else -> when {
                type is PsiArrayType -> 8
                type?.canonicalText?.startsWith("java.lang.") == true -> 8
                else -> 8
            }
        }.toLong()
    }
}