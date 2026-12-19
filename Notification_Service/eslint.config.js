// ESLint flat config: the recommended correctness rules, CommonJS on Node 22, jest globals in tests.
const js = require("@eslint/js");
const globals = require("globals");

module.exports = [
  { ignores: ["coverage/**", "node_modules/**"] },
  js.configs.recommended,
  {
    files: ["**/*.js"],
    languageOptions: { ecmaVersion: 2023, sourceType: "commonjs", globals: { ...globals.node } },
    rules: {
      "no-unused-vars": ["error", { argsIgnorePattern: "^_", caughtErrors: "none" }],
      eqeqeq: ["error", "always"],
      "no-console": "error"
    }
  },
  { files: ["src/tests/**/*.js"], languageOptions: { globals: { ...globals.jest } } }
];
