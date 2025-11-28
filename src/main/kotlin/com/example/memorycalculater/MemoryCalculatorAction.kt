package com.tyrt4.memorycalculator

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.ui.Messages
import com.intellij.psi.*
import com.intellij.psi.util.PsiTreeUtil

/**
 * AnAction, который запускает оценку использования памяти для кода вокруг
 * текущей позиции курсора (метод / класс / файл).
 *
 * - Получает Project, Editor и PSI_FILE из контекста события.
 * - Находит ближайший PsiMethod или PsiClass относительно курсора; если не найдено — берёт весь файл.
 * - Вычисляет суммарную оценку памяти через [MemoryCalculatorVisitor].
 * - Показывает результат в диалоговом окне.
 *
 * ВАЖНО: текущая реализация делает PSI-обход в том же потоке, что и действие — это может приводить
 * к предупреждениям о медленных операциях на EDT. Рекомендуется запускать расчёт в фоне
 * (Task.Backgroundable) и читать PSI внутри ReadAction.
 */
class MemoryCalculatorAction : AnAction("Calculate Memory Usage") {

    /**
     * Основной обработчик действия.
     *
     * Шаги:
     * 1. Берём текущий проект, редактор и PSI-файл из события. Если чего-то не хватает — выходим.
     * 2. Находим PSI элемент под курсором и определяем целевой элемент для анализа:
     *    сначала пробуем PsiMethod, затем PsiClass, иначе используем весь файл.
     * 3. Вызываем [calculateMemoryUsage] и выводим результат в окно.
     *
     * Бросаем любые исключения в catch и показываем пользователю ошибку.
     */
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.PSI_FILE) ?: return

        try {
            // элемент под курсором
            val element = psiFile.findElementAt(editor.caretModel.offset)

            // выбираем ближайший метод или класс; если не найдено — используем весь файл
            val targetElement = PsiTreeUtil.getParentOfType(element, PsiMethod::class.java)
                ?: PsiTreeUtil.getParentOfType(element, PsiClass::class.java)
                ?: psiFile

            // вычисляем оценку и показываем результат
            val totalMemory = calculateMemoryUsage(targetElement)
            Messages.showInfoMessage(project, "Estimated memory usage: $totalMemory bytes", "Memory Calculation")
        } catch (ex: Exception) {
            // показываем ошибку пользователю, если что-то пошло не так
            Messages.showErrorDialog(project, "Error calculating memory: ${ex.message}", "Calculation Error")
        }
    }

    /**
     * Обновление состояния действия (enable/visible).
     *
     * Действие доступно и видно только если есть проект, открытый редактор и PSI-файл.
     */
    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.EDITOR)
        val psiFile = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.PSI_FILE)
        e.presentation.isEnabledAndVisible = project != null && editor != null && psiFile != null
    }

    /**
     * Запускает посетителя [MemoryCalculatorVisitor] на переданном PSI-элементе
     * и возвращает суммарную оценку использования памяти (в байтах).
     */
    private fun calculateMemoryUsage(element: PsiElement): Long {
        val calculator = MemoryCalculatorVisitor()
        element.accept(calculator) // запускаем рекурсивный обход дерева PSI
        return calculator.totalMemory
    }
}

/**
 * Посетитель PSI-дерева, собирающий простую оценку использования памяти.
 *
 * Правила расчёта (упрощённо):
 * - для примитивов используется фиксированный размер (byte=1, int=4 и т.д.);
 * - для ссылочных типов и массивов возвращается размер ссылки (8 байт);
 * - при создании массива (+ new[]) пытаемся определить длину (инициализатор или литерал) и считаем:
 *     overhead (16) + componentSize * length
 *
 * Поле [totalMemory] аккумулирует результат.
 *
 * ВАЖНО: это грубая оценка — не учитывает выравнивание, объектную оболочку, поля JVM и т. п.
 */
class MemoryCalculatorVisitor : PsiRecursiveElementVisitor() {
    /**
     * Общая накопленная оценка использования памяти (в байтах).
     */
    var totalMemory: Long = 0

    /**
     * Основной метод-обход. Для интересующих нас типов (локальная переменная, поле, new-выражение)
     * вызываем соответствующие обработчики, затем продолжаем рекурсивно обход.
     *
     * Обратите внимание: тут мы используем `super.visitElement(element)` чтобы рекурсия прошла по детям.
     */
    override fun visitElement(element: PsiElement) {
        when (element) {
            is PsiLocalVariable -> handleVariable(element) // локальная переменная
            is PsiField -> handleVariable(element)         // поле класса
            is PsiNewExpression -> handleNewExpression(element) // new Type[...] или new Type()
        }
        super.visitElement(element)
    }

    /**
     * Обработка переменной (локальной или поля).
     *
     * Просто добавляем размер её типа.
     */
    private fun handleVariable(variable: PsiVariable) {
        totalMemory += getTypeSize(variable.type)
    }

    /**
     * Обработка выражения `new ...`:
     * - если это массив — рассчитываем размер массива;
     * - иначе — прибавляем размер типа (ссылка/объект).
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
     * Пытается оценить размер массива, созданного через `new`.
     *
     * Стратегия:
     * 1. Если есть инициализатор ( `{ a, b, c }` ) — берем его длину.
     * 2. Иначе, если первая размерная выражение является литералом (например `new int[10]`) — берём его значение.
     * 3. Иначе возвращаем значение по умолчанию: 10 элементов.
     *
     * Для оценки возвращается: overhead (16 байт) + componentSize * length.
     */
    private fun calculateArraySize(expr: PsiNewExpression, arrayType: PsiArrayType): Long {
        val componentSize = getTypeSize(arrayType.componentType)

        // если есть инициализатор (массивный литерал)
        val initializer = expr.arrayInitializer
        if (initializer != null) {
            val elementCount = initializer.initializers.size
            return 16 + componentSize * elementCount
        }

        // если задано выражение размера, попытаемся прочитать литерал
        val dimensions = expr.arrayDimensions
        if (dimensions.isNotEmpty()) {
            val dimension = dimensions[0]
            if (dimension is PsiLiteralExpression) {
                val length = (dimension.value as? Number)?.toLong() ?: 10L
                return 16 + componentSize * length
            }
        }

        // значение по умолчанию, если ничего не удалось определить
        return 16 + componentSize * 10
    }

    /**
     * Преобразует PsiType в простую оценку размера в байтах.
     *
     * - Примитивы: конкретные размеры.
     * - Массивы/объекты/строки и т. п. — считаются как ссылка (8 байт).
     */
    private fun getTypeSize(type: PsiType?): Long {
        return when (type?.canonicalText) {
            "byte", "boolean" -> 1L
            "short", "char" -> 2L
            "int", "float" -> 4L
            "long", "double" -> 8L
            else -> when {
                type is PsiArrayType -> 8L
                type?.canonicalText?.startsWith("java.lang.") == true -> 8L
                else -> 8L // ссылочный тип по умолчанию
            }
        }
    }
}
